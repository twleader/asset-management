package com.steven.assets.externalmaterials.client;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.externalmaterials.service.FubonTaiexIndexContract;
import com.steven.assets.externalmaterials.service.FubonTaiexIndexEvent;
import com.steven.assets.externalmaterials.service.FubonTaiexIndexIngestionService;
import com.steven.assets.externalmaterials.service.ExternalApiErrorLogWriter;
import com.steven.assets.externalmaterials.service.MarketClock;
import com.steven.assets.externalmaterials.service.port.TaiexStreamStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * One active pull connection to the adapter's normalized internal SSE response.
 * It owns no broker SDK and sends no data to any Spring endpoint.
 */
@Slf4j
@Component
public class FubonTaiexIndexStreamClient implements SmartLifecycle, TaiexStreamStatus {

    private static final String PATH = "/internal/market-data/taiex-index/stream";
    private static final String TOKEN_HEADER = "X-Internal-Service-Token";
    private static final Set<String> FIELDS = Set.of("symbol", "exchange", "type", "index", "time");
    private static final long[] BACKOFF_MILLIS = {250L, 500L, 1_000L, 2_000L, 5_000L};

    private final boolean fubonEnabled;
    private final boolean streamEnabled;
    private final String configuredSymbol;
    private final String baseUrl;
    private final String tokenPath;
    private final FubonTaiexIndexIngestionService ingestion;
    private final Transport transport;
    private final Sleeper sleeper;
    private final TokenReader tokenReader;
    private final ObjectMapper mapper;
    private final ExternalApiErrorLogWriter errorLogWriter;
    private final MarketClock clock;
    private volatile Run current;

    /** Stop/restart never reuses a previous stream's body, watchdog, failure latch or recovery request. */
    private static final class Run {
        final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
        final TaiexStreamFreshness freshness = new TaiexStreamFreshness();
        volatile InputStream body;
        boolean transportFailure;
    }

    @Autowired
    public FubonTaiexIndexStreamClient(
            @Value("${fubon.enabled:false}") boolean fubonEnabled,
            @Value("${fubon.taiex-index-stream.enabled:false}") boolean streamEnabled,
            @Value("${fubon.taiex-index-stream.symbol:}") String configuredSymbol,
            @Value("${fubon.base-url:http://fubon-broker-service:8080}") String baseUrl,
            @Value("${fubon.shared-token-path:/run/secrets/fubon/shared/internal-service-token}") String tokenPath,
            FubonTaiexIndexIngestionService ingestion, ExternalApiErrorLogWriter errorLogWriter, MarketClock clock) {
        this(fubonEnabled, streamEnabled, configuredSymbol, baseUrl, tokenPath, ingestion,
                new JdkTransport(), Thread::sleep, FubonSharedTokenReader::read, errorLogWriter, clock);
    }

    FubonTaiexIndexStreamClient(
            boolean fubonEnabled, boolean streamEnabled, String configuredSymbol, String baseUrl, String tokenPath,
            FubonTaiexIndexIngestionService ingestion, Transport transport, Sleeper sleeper, TokenReader tokenReader,
            ExternalApiErrorLogWriter errorLogWriter, MarketClock clock) {
        this.clock = clock;
        this.fubonEnabled = fubonEnabled;
        this.streamEnabled = streamEnabled;
        this.configuredSymbol = configuredSymbol == null ? "" : configuredSymbol.trim();
        this.baseUrl = baseUrl;
        this.tokenPath = tokenPath;
        this.ingestion = ingestion;
        this.transport = transport;
        this.sleeper = sleeper;
        this.tokenReader = tokenReader;
        this.mapper = new ObjectMapper(JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .build());
        this.errorLogWriter = errorLogWriter;
    }

    @Override
    public synchronized void start() {
        // Non-secret gates intentionally come first: a disabled/invalid feature must not even inspect
        // the token mount, much less issue an internal HTTP GET or retry loop.
        if (!nonSecretGateOpen() || current != null) return;
        String initialToken = tokenReader.read(tokenPath);
        if (initialToken == null || initialToken.isBlank()) {
            log.warn("Fubon TAIEX stream is unavailable reason=MISCONFIGURED");
            return;
        }
        URI endpoint = endpointUri();
        if (endpoint == null) {
            log.warn("Fubon TAIEX stream is unavailable reason=INVALID_BASE_URL");
            return;
        }
        Run run = new Run();
        current = run;
        run.workers.submit(() -> watch(run));
        run.workers.submit(() -> consumeLoop(endpoint, initialToken, run));
    }

    @Override
    public synchronized void stop() {
        Run run = current;
        if (run == null) return;
        current = null;
        run.workers.shutdownNow();
        closeQuietly(run.body);
    }

    @Override
    public boolean isRunning() {
        return current != null;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    private boolean nonSecretGateOpen() {
        return fubonEnabled && streamEnabled && FubonTaiexIndexContract.validSymbol(configuredSymbol);
    }

    private void watch(Run run) {
        while (current == run) {
            try {
                try {
                    checkFreshness(run);
                } catch (RuntimeException unavailable) {
                    // A transient monitoring fault must not silently kill this lifecycle's watchdog.
                    synchronized (this) {
                        run.freshness.pause();
                    }
                    recordFailure(run, new IllegalStateException("TAIEX_MONITOR_UNAVAILABLE"));
                }
                Thread.sleep(5_000);
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    // Can run even when the HTTP reader is waiting indefinitely for the next byte.
    void checkFreshness() {
        Run run = current;
        if (run != null) checkFreshness(run);
    }

    private void checkFreshness(Run run) {
        boolean knownOpen = clock.isTwMarketOpenKnown().orElse(false);
        Instant now = clock.instant();
        InputStream expired;
        boolean first;
        synchronized (this) {
            if (current != run || !run.freshness.needsRecovery(now, knownOpen) || run.body == null) return;
            expired = run.body;
            run.body = null;
            first = run.freshness.requestRecovery();
            // The timeout-induced EOF or an unsuccessful reconnect is part of this same outage.
            run.transportFailure = true;
        }
        closeQuietly(expired);
        if (first && current == run) {
            log.warn("富邦加權指數超過 90 秒未更新，重新訂閱 reason=TAIEX_SOURCE_STALE");
            writeFailure(new IllegalStateException("富邦加權指數超過 90 秒未更新，重新訂閱 TAIEX_SOURCE_STALE"));
        }
    }

    private boolean takeRecovery(Run run) {
        synchronized (this) {
            if (current != run || !run.freshness.pending()) return false;
        }
        // A reconnect may have crossed the session boundary during backoff.
        boolean knownOpen = clock.isTwMarketOpenKnown().orElse(false);
        synchronized (this) {
            return current == run && run.freshness.takeRecovery(clock.instant(), knownOpen);
        }
    }

    private void consumeLoop(URI endpoint, String token, Run run) {
        int failures = 0;
        String currentToken = token;
        try {
            while (current == run) {
                InputStream ownedBody = null;
                boolean recover = takeRecovery(run);
                if (current != run) return;
                try (RawResponse response = transport.open(endpoint, currentToken, recover)) {
                    if (current != run) return;
                    if (response == null || response.statusCode() != 200 || response.body() == null) {
                        recordFailure(run, new IllegalStateException("Fubon TAIEX stream rejected response"));
                    } else {
                        ownedBody = response.body();
                        synchronized (this) {
                            if (current != run) return;
                            run.body = ownedBody;
                        }
                        consumeBody(ownedBody, run);
                        if (run.body == ownedBody) recordFailure(run, new java.io.EOFException("Fubon TAIEX stream EOF"));
                    }
                } catch (Exception failure) {
                    if (ownedBody == null || run.body == ownedBody) recordFailure(run, failure);
                } finally {
                    run.body = null;
                }
                if (current != run) return;
                try {
                    sleeper.sleep(BACKOFF_MILLIS[failures]);
                    failures = Math.min(failures + 1, BACKOFF_MILLIS.length - 1);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (current != run) return;
                currentToken = tokenReader.read(tokenPath);
                if (currentToken == null || currentToken.isBlank()) {
                    log.warn("Fubon TAIEX stream is unavailable reason=MISCONFIGURED");
                    return;
                }
            }
        } finally {
            synchronized (this) {
                if (current == run) stop();
            }
        }
    }

    private void consumeBody(InputStream input, Run run) throws IOException {
        // Bound both line and frame before decoding, including SSE comment/heartbeat bytes.
        BufferedInputStream reader = new BufferedInputStream(input);
        ByteArrayOutputStream line = new ByteArrayOutputStream(256);
        Frame frame = new Frame();
        int bytes = 0;
        int value;
        while (current == run && run.body == input && (value = reader.read()) != -1) {
            if (++bytes > 16 * 1024) throw new IOException("TAIEX_FRAME_TOO_LARGE");
            if (value != '\n') {
                line.write(value);
                continue;
            }
            byte[] raw = line.toByteArray();
            line.reset();
            int len = raw.length > 0 && raw[raw.length - 1] == '\r' ? raw.length - 1 : raw.length;
            if (len == 0) {
                dispatch(frame, run, input);
                frame = new Frame();
                bytes = 0;
            } else {
                String field = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw, 0, len)).toString();
                if (!field.startsWith(":")) frame.accept(field);
            }
        }
    }

    private void dispatch(Frame frame, Run run, InputStream input) {
        // Heartbeats and unrelated SSE topics have no market-data loss semantics.  Once the
        // adapter identifies a TAIEX event, however, any incomplete or rejected shape is a
        // producer failure and must be surfaced once through the stream's failure latch.
        if (current != run || run.body != input || !frame.targetEvent()) return;
        if (!frame.complete()) {
            recordFailure(run, new IllegalStateException("Fubon TAIEX stream malformed target frame"));
            return;
        }
        try {
            JsonNode root = mapper.readTree(frame.data);
            if (root == null || !root.isObject() || !fieldNames(root).equals(FIELDS)) {
                recordFailure(run, new IllegalStateException("Fubon TAIEX stream target schema reject"));
                return;
            }
            JsonNode symbol = root.get("symbol");
            JsonNode exchange = root.get("exchange");
            JsonNode type = root.get("type");
            JsonNode index = root.get("index");
            JsonNode micros = root.get("time");
            if (!symbol.isTextual() || !configuredSymbol.equals(symbol.textValue())
                    || !exchange.isTextual() || !"TWSE".equals(exchange.textValue())
                    || !type.isTextual() || !"INDEX".equals(type.textValue())
                    || !index.isTextual() || FubonTaiexIndexContract.parsePositiveCanonicalIndex(index.textValue()) == null
                    || !micros.isIntegralNumber() || !micros.canConvertToLong() || micros.longValue() <= 0
                    || !Long.toString(micros.longValue()).equals(frame.id)) {
                recordFailure(run, new IllegalStateException("Fubon TAIEX stream target schema reject"));
                return;
            }
            if (current != run || run.body != input) return;
            var result = ingestion.ingest(new FubonTaiexIndexEvent(symbol.textValue(), exchange.textValue(),
                    type.textValue(), index.textValue(), micros.longValue()));
            if (result == FubonTaiexIndexIngestionService.IngestionOutcome.DB_APPLIED) {
                Instant source = FubonTaiexIndexContract.instantFromMicros(micros.longValue());
                synchronized (this) {
                    if (current == run && run.body == input && run.freshness.committed(source, clock.instant())) {
                        run.transportFailure = false;
                    }
                }
            }
        } catch (Exception invalid) {
            recordFailure(run, invalid);
        }
    }

    private void recordFailure(Run run, Throwable failure) {
        synchronized (this) {
            if (current != run || run.transportFailure) return;
            run.transportFailure = true;
        }
        if (current == run) {
            log.warn("Fubon TAIEX stream unavailable reason={}", failure.getClass().getSimpleName());
            writeFailure(failure);
        }
    }

    private void writeFailure(Throwable failure) {
        if (errorLogWriter != null) {
            errorLogWriter.record("FUBON_TAIEX_INDEX_STREAM", "加權指數串流", failure, clock.instant());
        }
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new HashSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private URI endpointUri() {
        try {
            URI base = URI.create(baseUrl == null ? "" : baseUrl.trim());
            String path = base.getPath();
            if (!("http".equalsIgnoreCase(base.getScheme()) || "https".equalsIgnoreCase(base.getScheme()))
                    || base.getHost() == null || base.getUserInfo() != null || base.getQuery() != null
                    || base.getFragment() != null || !(path == null || path.isEmpty() || "/".equals(path))) {
                return null;
            }
            return URI.create(base.toString().replaceAll("/$", "") + PATH);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static void closeQuietly(InputStream input) {
        if (input == null) return;
        try {
            input.close();
        } catch (IOException ignored) {
            // No data value is logged from a shutdown path.
        }
    }

    private static final class Frame {
        private String event;
        private String id;
        private String data;
        private boolean invalid;

        void accept(String line) {
            int separator = line.indexOf(':');
            if (separator <= 0) {
                invalid = true;
                return;
            }
            String field = line.substring(0, separator);
            String value = line.substring(separator + 1);
            if (value.startsWith(" ")) value = value.substring(1);
            switch (field) {
                case "event" -> {
                    if (event != null) invalid = true;
                    else event = value;
                }
                case "id" -> {
                    if (id != null) invalid = true;
                    else id = value;
                }
                case "data" -> {
                    if (data != null) invalid = true;
                    else data = value;
                }
                default -> invalid = true;
            }
        }

        boolean complete() {
            return !invalid && targetEvent() && id != null && !id.isBlank()
                    && data != null && !data.isBlank();
        }

        boolean targetEvent() {
            return "taiex-index".equals(event);
        }
    }

    record RawResponse(int statusCode, InputStream body) implements AutoCloseable {
        @Override
        public void close() {
            closeQuietly(body);
        }
    }

    @FunctionalInterface
    interface Transport {
        RawResponse open(URI endpoint, String token, boolean recover) throws Exception;
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    @FunctionalInterface
    interface TokenReader {
        String read(String path);
    }

    static final class JdkTransport implements Transport {
        private final Duration headerDeadline;

        JdkTransport() {
            this(Duration.ofSeconds(10));
        }

        JdkTransport(Duration headerDeadline) {
            this.headerDeadline = headerDeadline;
        }

        private final HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1)
                .build();

        @Override
        public RawResponse open(URI endpoint, String token, boolean recover) throws Exception {
            var request = HttpRequest.newBuilder(endpoint)
                    .header("Accept", "text/event-stream")
                    .header(TOKEN_HEADER, token);
            if (recover) request.header("X-Taiex-Recover", "stale");
            // Bound only the header wait. A healthy stream has no lifetime deadline.
            var pending = http.sendAsync(request.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            try {
                var response = pending.get(headerDeadline.toMillis(), TimeUnit.MILLISECONDS);
                return new RawResponse(response.statusCode(), response.body());
            } catch (Exception cancelled) {
                pending.thenAccept(late -> closeQuietly(late.body()));
                pending.cancel(true);
                throw cancelled;
            }
        }
    }
}
