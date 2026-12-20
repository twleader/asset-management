package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.service.ExternalApiErrorLogWriter;
import com.steven.assets.externalmaterials.service.FubonTaiexIndexIngestionService;
import com.steven.assets.externalmaterials.service.FubonTaiexIndexIngestionService.IngestionOutcome;
import com.steven.assets.externalmaterials.service.MarketClock;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class TaiexStreamFreshnessTest {
    private static final Instant START = Instant.parse("2026-12-18T01:00:00Z");

    @Test
    void closedUnknownAndNextSessionCancelPendingRecoveryAndRestartGrace() {
        var state = new TaiexStreamFreshness();
        assertThat(state.needsRecovery(START, true)).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(89), true)).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(90), true)).isTrue();
        assertThat(state.requestRecovery()).isTrue();
        assertThat(state.takeRecovery(START.plusSeconds(91), false)).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(200), false)).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(250), true)).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(339), true)).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(340), true)).isTrue();
        assertThat(state.requestRecovery()).isFalse();
        assertThat(state.takeRecovery(START.plusSeconds(86400), true)).isFalse();
    }

    @Test
    void eventTimeNotReceiptTimeControlsExpiryAndOnlyNewValidPointsClearTheLatch() {
        var state = new TaiexStreamFreshness();
        state.needsRecovery(START, true);
        assertThat(state.committed(START.plusSeconds(1), START.plusSeconds(80))).isTrue();
        assertThat(state.committed(START.plusSeconds(1), START.plusSeconds(81))).isFalse();
        assertThat(state.committed(START, START.plusSeconds(81))).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(91), true)).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(92), true)).isTrue();
        assertThat(state.requestRecovery()).isTrue();
        assertThat(state.takeRecovery(START.plusSeconds(93), true)).isTrue();
        assertThat(state.takeRecovery(START.plusSeconds(93), true)).isFalse();
        assertThat(state.committed(START, START.plusSeconds(94))).isFalse();
        assertThat(state.committed(START.plusSeconds(125), START.plusSeconds(94))).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(182), true)).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(183), true)).isTrue();
        assertThat(state.requestRecovery()).isFalse();
        assertThat(state.committed(START.plusSeconds(184), START.plusSeconds(184))).isTrue();
        assertThat(state.takeRecovery(START.plusSeconds(184), true)).isFalse();
        assertThat(state.needsRecovery(START.plusSeconds(275), true)).isTrue();
        assertThat(state.requestRecovery()).isTrue();
    }

    @Test
    void missingHeadersHaveADeadlineEvenBeforeThereIsAnyBodyToClose() throws Exception {
        var pending = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                pending.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            var transport = new FubonTaiexIndexStreamClient.JdkTransport(Duration.ofMillis(250));
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            assertThatThrownBy(() -> transport.open(endpoint, "fixture", false)).isInstanceOf(TimeoutException.class);
        } finally {
            pending.countDown();
            server.stop(0);
        }
    }

    @Test
    void stalledRealHttpResponseIsRetiredAndNextAuthenticatedGetRequestsRecovery() throws Exception {
        var now = new AtomicReference<>(START);
        var open = new AtomicReference<Optional<Boolean>>(Optional.empty());
        var clock = mock(MarketClock.class);
        when(clock.instant()).thenAnswer(call -> now.get());
        when(clock.isTwMarketOpenKnown()).thenAnswer(call -> open.get());
        var writer = mock(ExternalApiErrorLogWriter.class);
        var ingestion = mock(FubonTaiexIndexIngestionService.class);
        var consumed = new LinkedBlockingQueue<Integer>();
        var events = new AtomicInteger();
        when(ingestion.ingest(any())).thenAnswer(call -> {
            int ordinal = events.incrementAndGet();
            if (ordinal % 2 == 0) {
                consumed.add(ordinal / 2);
                return IngestionOutcome.DB_STALE_OR_EQUAL;
            }
            return switch (ordinal) {
                case 1 -> IngestionOutcome.DB_FAILED;
                case 3 -> IngestionOutcome.CANONICAL_CACHE_REPAIR;
                default -> IngestionOutcome.DB_APPLIED;
            };
        });
        var requests = new CopyOnWriteArrayList<String>();
        var hold = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(pool);
            server.createContext("/internal/market-data/taiex-index/stream", exchange -> {
                try (exchange) {
                    var headers = exchange.getRequestHeaders();
                    requests.add(exchange.getRequestMethod() + "/" + headers.getFirst("X-Internal-Service-Token")
                            + "/" + headers.getFirst("X-Taiex-Recover"));
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, 0);
                    // Third connection replays an old source time even though the DB reports APPLIED.
                    var time = requests.size() == 3 ? START : now.get();
                    long micros = time.getEpochSecond() * 1_000_000;
                    String frame = "event: taiex-index\nid: " + micros + "\ndata: "
                            + "{\"symbol\":\"IX0001\",\"exchange\":\"TWSE\",\"type\":\"INDEX\","
                            + "\"index\":\"37028.17\",\"time\":" + micros + "}\n\n";
                    var out = exchange.getResponseBody();
                    out.write((frame + frame + ": heartbeat\n\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    hold.await(15, TimeUnit.SECONDS);
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            var client = new FubonTaiexIndexStreamClient(true, true, "IX0001",
                    "http://127.0.0.1:" + server.getAddress().getPort(), "unused", ingestion,
                    new FubonTaiexIndexStreamClient.JdkTransport(), millis -> {}, path -> "fixture", writer, clock);
            try {
                client.start();
                assertThat(consumed.poll(3, TimeUnit.SECONDS)).isEqualTo(1);
                client.checkFreshness();
                now.set(START.plusSeconds(300));
                client.checkFreshness();  // unknown calendar
                open.set(Optional.of(false));
                client.checkFreshness();  // closed
                open.set(Optional.of(true));
                client.checkFreshness();  // opens
                now.set(START.plusSeconds(389));
                client.checkFreshness();
                verifyNoInteractions(writer);
                assertThat(requests).containsExactly("GET/fixture/null");

                // Held HTTP response, failed commit, repair and stale replay must not renew the lease.
                for (int i = 0; i < 3; i++) {
                    now.set(START.plusSeconds(390 + i * 90L));
                    client.checkFreshness();
                    assertThat(consumed.poll(3, TimeUnit.SECONDS)).isEqualTo(i + 2);
                    client.checkFreshness();
                    verify(writer, times(1)).record(eq("FUBON_TAIEX_INDEX_STREAM"), eq("加權指數串流"),
                            argThat(t -> t.getMessage().contains("TAIEX_SOURCE_STALE")), any());
                }
                assertThat(requests).containsExactly("GET/fixture/null", "GET/fixture/stale",
                        "GET/fixture/stale", "GET/fixture/stale");
                // The fourth connection supplied a newly committed point. It is still current at 90s.
                now.set(START.plusSeconds(660));
                client.checkFreshness();
                assertThat(requests).hasSize(4);
                now.set(START.plusSeconds(661));
                client.checkFreshness();
                assertThat(consumed.poll(3, TimeUnit.SECONDS)).isEqualTo(5);
                verify(writer, times(2)).record(eq("FUBON_TAIEX_INDEX_STREAM"), any(), any(), any());
            } finally {
                client.stop();
                hold.countDown();
                server.stop(0);
            }
        }
    }
}
