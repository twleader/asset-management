package com.steven.assets.externalmaterials.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.externalmaterials.model.marketdata.DividendData.DividendEvent;
import com.steven.assets.externalmaterials.model.marketdata.DividendNormalization;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 以本機 loopback 伺服器驗證，不連外網。 */
class TwseEtfDistributionClientTest {
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1), TO = LocalDate.of(2028, 12, 31);
    private static final String FIELDS = """
            ["證券代號","證券簡稱","除息交易日","收益分配基準日","收益分配發放日","收益分配金額 (每1受益權益單位)","收益分配標準 (102年度起啟用)","公告年度"]""";

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> agents = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private volatile int status = 200;
    private volatile byte[] body = new byte[0];

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestURI().toString());
            agents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
            exchange.sendResponseHeaders(status, 0); // 長度 0 代表分段傳輸，不宣告 Content-Length
            try (var out = exchange.getResponseBody()) { out.write(body); }
            catch (java.io.IOException ignored) { /* 超過上限時用戶端會先中斷 */ }
        });
        server.start();
    }
    @AfterEach void stop() { server.stop(0); }

    private TwseEtfDistributionClient client() {
        return new TwseEtfDistributionClient(HttpClient.newHttpClient(), new ObjectMapper(),
                "http://127.0.0.1:" + server.getAddress().getPort() + "/rwd/zh/ETF/etfDiv");
    }
    private static String row(String code, String ex, String payment, String amount) {
        return "[\"%s\",\"名稱\",%s,\"116年01月30日\",%s,%s,\"說明\",115]".formatted(code, quote(ex), quote(payment), quote(amount));
    }
    private static String quote(String value) { return value == null ? "null" : "\"" + value + "\""; }
    private void rows(String... rows) { payload("ok", FIELDS, "[" + String.join(",", rows) + "]"); }
    private void payload(String state, String fields, String data) {
        body = "{\"status\":\"%s\",\"title\":\"ETF 分配收益\",\"data\":%s,\"fields\":%s}".formatted(state, data, fields)
                .getBytes(StandardCharsets.UTF_8);
    }
    private Map<String, List<DividendEvent>> fetch() { return client().fetch(FROM, TO).eventsByCode(); }

    @Test void parsesAnnouncedAndPendingAmountsWithOneRequest() {
        rows(row("0056", "116年01月22日", "116年02月23日", null), row("0056", "115年10月22日", "115年11月11日", "1.72"),
                row("00697B", "115年12月21日", "116年01月11日", ""));
        var result = client().fetch(FROM, TO);
        assertThat(requests).containsExactly("/rwd/zh/ETF/etfDiv?startDate=20260101&endDate=20281231&response=json");
        assertThat(agents).containsExactly("Mozilla/5.0");
        assertThat(result.sourceUrl()).endsWith(requests.getFirst());
        assertThat(result.eventsByCode().get("0056")).satisfiesExactly(
                paid -> {
                    assertThat(paid.cashDividend()).isEqualByComparingTo("1.72");
                    assertThat(paid.cashPaymentDate()).isEqualTo("2026-11-11");
                },
                pending -> {
                    assertThat(pending.year()).isEqualTo(2027);
                    assertThat(pending.cashDividend()).isNull();
                    assertThat(pending.stockDividend()).isNull();
                    assertThat(pending.exDividendDate()).isEqualTo("2027-01-22");
                    assertThat(pending.exRightsDate()).isNull();
                    assertThat(pending.cashPaymentDate()).isEqualTo("2027-02-23");
                    assertThat(pending.upstreamComponentId()).isEqualTo(
                            DividendNormalization.componentId("EXCHANGE_ETF_DISTRIBUTION", "0056", "2027-01-22"));
                });
        assertThat(result.eventsByCode().get("00697B")).singleElement()
                .satisfies(event -> assertThat(event.cashDividend()).isNull());
    }

    @Test void badRowRejectsOnlyItsOwnCode() {
        String good = row("0056", "116年01月22日", "116年02月23日", "1.72");
        for (String bad : List.of(row("00713", "2026/12/21", "116年01月11日", "1"), row("00713", "115年02月30日", "116年01月11日", "1"),
                row("00713", "115年12月21日", "待公告", "1"), row("00713", "115年12月21日", "115年12月20日", "1"),
                row("00713", "115年12月21日", "116年01月11日", "0"), row("00713", "115年12月21日", "116年01月11日", "-1"),
                row("00713", "115年12月21日", "116年01月11日", "未定"), "[\"00713\",\"名稱\"]")) {
            rows(row("00713", "115年09月21日", "115年10月11日", "1"), bad, good);
            assertThat(fetch()).as(bad).containsOnlyKeys("0056");
        }
    }

    @Test void mergesEqualSameDayRowsAndDropsOnlyAConflictingDate() {
        rows(row("00900", "115年05月19日", "115年06月11日", "0.075"), row("00900", "115年05月19日", "115年06月11日", "0.0750"));
        assertThat(fetch().get("00900")).singleElement()
                .satisfies(event -> assertThat(event.cashDividend()).isEqualByComparingTo("0.075"));
        for (String conflict : List.of(row("00900", "115年05月19日", "115年06月12日", "0.075"),
                row("00900", "115年05月19日", "115年06月11日", "0.08"), row("00900", "115年05月19日", "115年06月11日", null))) {
            rows(row("00900", "115年05月19日", "115年06月11日", "0.075"), conflict, row("00900", "115年08月19日", "115年09月11日", "0.1"));
            assertThat(fetch().get("00900")).extracting(DividendEvent::exDividendDate).containsExactly("2026-08-19");
        }
    }

    @Test void skipsBlankPaymentDatesAndRowsOutsideTheRequestedScope() {
        rows(row("0056", "115年10月22日", null, "1.72"), row("0056", "115年07月21日", " ", "1.35"),
                row("0056", "115年04月23日", "115年05月14日", "1.0"), row("00713", "114年12月31日", "115年01月20日", "1"),
                row("00713", "115年01月01日", "115年01月20日", "1"), row("00878", "118年01月01日", "118年01月20日", "1"));
        var result = fetch();
        assertThat(result).containsOnlyKeys("0056", "00713");
        assertThat(result.get("0056")).extracting(DividendEvent::exDividendDate).containsExactly("2026-04-23");
        assertThat(result.get("00713")).extracting(DividendEvent::exDividendDate).containsExactly("2026-01-01");
    }

    @Test void schemaChangesAndNonSuccessResponsesRejectTheWholeBatch() {
        String data = "[" + row("0056", "116年01月22日", "116年02月23日", "1.72") + "]";
        payload("error", FIELDS, data); assertRejected("status");
        payload("ok", FIELDS.replace("收益分配發放日", "發放日"), data); assertRejected("fields");
        payload("ok", FIELDS.replace("\"證券代號\",\"證券簡稱\"", "\"證券簡稱\",\"證券代號\""), data); assertRejected("fields");
        payload("ok", "[\"證券代號\"]", data); assertRejected("fields");
        payload("ok", FIELDS, "{}"); assertRejected("data");
        body = "<html>".getBytes(StandardCharsets.UTF_8); assertRejected("讀取失敗");
        payload("ok", FIELDS, data);
        for (int code : new int[]{307, 404, 503}) { status = code; assertRejected("HTTP " + code); }
    }

    @Test void oversizedChunkedBodyIsRejected() {
        rows(row("0056", "116年01月22日", "116年02月23日", "1.72"));
        // 以合法 JSON 後綴空白超量，證明拒絕原因是大小而不是格式。
        byte[] large = java.util.Arrays.copyOf(body, TwseEtfDistributionClient.BODY_LIMIT + 1);
        java.util.Arrays.fill(large, body.length, large.length, (byte) ' ');
        body = large;
        assertRejected("讀取失敗");
        body = java.util.Arrays.copyOf(large, TwseEtfDistributionClient.BODY_LIMIT);
        assertThat(fetch()).containsOnlyKeys("0056");
    }

    private void assertRejected(String reason) {
        assertThatThrownBy(this::fetch).isInstanceOf(IllegalStateException.class).hasMessageContaining(reason);
    }
}
