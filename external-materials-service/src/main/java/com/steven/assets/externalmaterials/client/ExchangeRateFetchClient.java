package com.steven.assets.externalmaterials.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.externalmaterials.model.marketdata.ExchangeRateData.RateBar;
import com.steven.assets.externalmaterials.model.marketdata.FxQuoteBasis;
import com.steven.assets.externalmaterials.model.marketdata.FxRateQuote;
import com.steven.assets.externalmaterials.model.marketdata.FxSourceEvidence;
import com.steven.assets.externalmaterials.service.port.ExchangeRateHistorySourcePort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * 匯率歷史資料抓取（FinMind TaiwanExchangeRate）。
 * 從 backend HistoricalDataService 抽出，集中外部 API 呼叫於本服務。
 */
@Slf4j
@Component
public class ExchangeRateFetchClient implements ExchangeRateHistorySourcePort {

    private static final String UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");
    private final String finmindToken;

    public ExchangeRateFetchClient(@Value("${finmind.token:${FINMIND_TOKEN:}}") String finmindToken) {
        this.finmindToken = finmindToken == null ? "" : finmindToken.trim();
    }

    /** 美元保留原文憑證，其他基金幣別沿用原有的現金優先規則。 */
    @Override
    public List<RateBar> fetchRange(String currency, LocalDate since) {
        if (FxQuoteBasis.REQUIRED.containsKey(currency)) throw new IllegalArgumentException("FX_QUOTE_BASIS_REQUIRED");
        return fetch(currency, since, (raw, url, capturedAt) -> parseRates(currency, raw, url, capturedAt));
    }

    /** 日圓及人民幣只採即期，韓圓只採現金。與銀行盤中價使用相同的中立報價模型。 */
    @Override
    public List<FxRateQuote> fetchQuotedRange(String currency, LocalDate since) {
        if (!FxQuoteBasis.REQUIRED.containsKey(currency)) throw new IllegalArgumentException("FX_CURRENCY_UNSUPPORTED");
        return fetch(currency, since, (raw, url, capturedAt) -> parseQuotedRates(currency, raw, capturedAt));
    }

    @FunctionalInterface
    private interface RateParser<T> {
        List<T> parse(String raw, String url, Instant capturedAt) throws IOException;
    }

    private <T> List<T> fetch(String currency, LocalDate since, RateParser<T> parser) {
        try {
            String url = "https://api.finmindtrade.com/api/v4/data?dataset=TaiwanExchangeRate"
                    + "&data_id=" + currency + "&start_date=" + since
                    + ("USD".equals(currency) || FxQuoteBasis.REQUIRED.containsKey(currency)
                    ? "&end_date=" + LocalDate.now(TAIPEI) : "");
            HttpRequest.Builder b = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(30))
                    .header("User-Agent", UA)
                    .header("Accept", "application/json")
                    .header("Accept-Encoding", "identity");
            if (!finmindToken.isEmpty()) {
                b.header("Authorization", "Bearer " + finmindToken);
            }
            HttpResponse<String> resp = httpClient.send(b.GET().build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.warn("FinMind TaiwanExchangeRate {} 回應 {}", currency, resp.statusCode());
                return List.of();
            }
            return parser.parse(resp.body(), url, Instant.now());
        } catch (Exception e) {
            log.warn("FinMind TaiwanExchangeRate {} 抓取失敗: {}", currency, e.getMessage());
            return List.of();
        }
    }

    private static Iterable<JsonNode> rows(String raw) throws IOException {
        JsonNode root = new ObjectMapper().readTree(raw);
        if (root.path("status").asInt() != 200 || !root.path("data").isArray()) return List.of();
        return root.path("data");
    }

    static List<FxRateQuote> parseQuotedRates(String currency, String raw, Instant capturedAt) throws IOException {
        String basis = FxQuoteBasis.REQUIRED.get(currency);
        if (basis == null) return List.of();
        String prefix = FxQuoteBasis.SPOT.equals(basis) ? "spot_" : "cash_";
        LocalDate today = capturedAt.atZone(TAIPEI).toLocalDate();
        List<FxRateQuote> out = new ArrayList<>();
        for (JsonNode row : rows(raw)) {
            if (!currency.equals(row.path("currency").asText())) continue;
            LocalDate date;
            try {
                date = LocalDate.parse(row.path("date").asText());
            } catch (DateTimeParseException invalid) {
                continue;
            }
            if (date.isAfter(today)) continue;
            BigDecimal buy = decimal(row, prefix + "buy", 5);
            BigDecimal sell = decimal(row, prefix + "sell", 5);
            if (FxQuoteBasis.validPair(buy, sell)) {
                out.add(new FxRateQuote(date, buy, sell, basis));
            }
        }
        return List.copyOf(out);
    }

    static List<RateBar> parseRates(String currency, String raw, String url, Instant capturedAt)
            throws IOException {
        FxSourceEvidence evidence = "USD".equals(currency)
                ? new FxSourceEvidence("FINMIND_TAIWAN_EXCHANGE_RATE", url, raw, capturedAt) : null;
        List<RateBar> out = new ArrayList<>();
        for (JsonNode row : rows(raw)) {
            if (!currency.equals(row.path("currency").asText())) continue;
            LocalDate date = LocalDate.parse(row.path("date").asText());
            BigDecimal buy = decimal(row, evidence != null ? "spot_buy" : "cash_buy", 4);
            BigDecimal sell = decimal(row, evidence != null ? "spot_sell" : "cash_sell", 4);
            if (evidence != null) {
                if (!evidence.matches(currency, date, buy, sell)) continue;
            } else {
                if (buy == null || buy.signum() <= 0) buy = decimal(row, "spot_buy", 4);
                if (sell == null || sell.signum() <= 0) sell = decimal(row, "spot_sell", 4);
                if (buy == null && sell == null) continue;
            }
            out.add(new RateBar(date, buy, sell, evidence));
        }
        return List.copyOf(out);
    }

    private static BigDecimal decimal(JsonNode row, String field, int scale) {
        JsonNode n = row.path(field);
        if (n.isMissingNode() || n.isNull()) return null;
        String s = n.asText("");
        if (s.isBlank() || "null".equalsIgnoreCase(s)) return null;
        try {
            return new BigDecimal(s).setScale(scale, java.math.RoundingMode.HALF_UP);
        } catch (Exception e) {
            return null;
        }
    }
}
