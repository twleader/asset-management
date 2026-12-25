package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.service.port.MarketDataTransportPort;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** {@link MarketDataTransportPort} 的 HTTP 與 curl 實作。 */
@Component
public class MarketDataHttpTransport implements MarketDataTransportPort {

    private static final String UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    // Yahoo crumb / quoteSummary（topHoldings）的反 bot WAF 對長 Chrome UA 一律回 429（Too Many Requests），
    // 僅短 UA "Mozilla/5.0" 放行（v8/chart 端點則長 UA 可用）。故獨立常數只用於 crumb + quoteSummary。
    private static final String YAHOO_UA = "Mozilla/5.0";

    // Yahoo crumb / quoteSummary 改走 curl 子程序，cookie 暫存於此檔。
    private static final String YAHOO_COOKIE_FILE = "/tmp/yahoo-cookies.txt";

    private final String finmindToken;
    private final HttpClient httpClient;
    private final CurlRunner curl;

    @Autowired
    public MarketDataHttpTransport(@Value("${finmind.token:${FINMIND_TOKEN:}}") String finmindToken) {
        this(finmindToken, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build(), MarketDataHttpTransport::runCurl);
    }

    MarketDataHttpTransport(String finmindToken, HttpClient httpClient, CurlRunner curl) {
        this.finmindToken = finmindToken == null ? "" : finmindToken.trim();
        this.httpClient = httpClient;
        this.curl = curl;
    }

    @Override
    public TextResponse getPage(String url) throws Exception {
        return send(request(url, Duration.ofSeconds(20))
                .header("Accept", "application/json, text/html, */*")
                .header("Accept-Language", "zh-TW,zh;q=0.9,en-US;q=0.8,en;q=0.7")
                .header("Accept-Encoding", "identity")
                .header("Referer", "https://finance.yahoo.com/"));
    }

    @Override
    public TextResponse get(String url, Duration timeout, Map<String, String> headers) throws Exception {
        HttpRequest.Builder request = request(url, timeout);
        headers.forEach(request::header);
        return send(request);
    }

    @Override
    public TextResponse getFinMind(String url, Duration timeout) throws Exception {
        HttpRequest.Builder request = request(url, timeout)
                .header("Accept", "application/json")
                .header("Accept-Encoding", "identity");
        if (!finmindToken.isEmpty()) request.header("Authorization", "Bearer " + finmindToken);
        return send(request);
    }

    @Override
    public String fetchYahooChart(String url, boolean mergeErrorOutput) throws Exception {
        return curl.run(List.of("-s", "-H", "User-Agent: Mozilla/5.0", url), mergeErrorOutput);
    }

    @Override
    public String fetchStockNameList(String url) throws Exception {
        return curl.run(List.of("-s", "-m", "25", "-A", UA, url), true);
    }

    /**
     * 改用 curl 子程序（而非 Java HttpClient）：Yahoo 的反 bot WAF 會依 TLS/HTTP
     * 指紋辨識 Java HttpClient 並對 getcrumb / quoteSummary 一律回 429（同容器、同 IP 的 curl 卻正常）。
     * 流程：fc.yahoo.com prime A1/A3 cookie 到 cookie 檔（回 404 但 Set-Cookie）→ /v1/test/getcrumb 取 crumb。
     */
    @Override
    public String fetchYahooCrumb() throws Exception {
        curl.run(List.of("-s", "-c", YAHOO_COOKIE_FILE, "-A", YAHOO_UA, "https://fc.yahoo.com"), true);
        return curl.run(List.of("-s", "-b", YAHOO_COOKIE_FILE, "-A", YAHOO_UA,
                "https://query2.finance.yahoo.com/v1/test/getcrumb"), true);
    }

    @Override
    public String fetchYahooWithCookie(String url) throws Exception {
        return curl.run(List.of("-s", "-b", YAHOO_COOKIE_FILE, "-A", YAHOO_UA, url), true);
    }

    private static HttpRequest.Builder request(String url, Duration timeout) {
        return HttpRequest.newBuilder().uri(URI.create(url)).timeout(timeout).header("User-Agent", UA);
    }

    private TextResponse send(HttpRequest.Builder request) throws Exception {
        HttpResponse<String> response = httpClient.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
        return new TextResponse(response.statusCode(), response.body());
    }

    /** 執行 curl 並回傳標準輸出。 */
    private static String runCurl(List<String> arguments, boolean mergeErrorOutput) throws Exception {
        List<String> command = new ArrayList<>(arguments.size() + 1);
        command.add("curl");
        command.addAll(arguments);
        ProcessBuilder builder = new ProcessBuilder(command);
        if (mergeErrorOutput) builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();
        return output;
    }

    @FunctionalInterface
    interface CurlRunner {
        String run(List<String> arguments, boolean mergeErrorOutput) throws Exception;
    }
}
