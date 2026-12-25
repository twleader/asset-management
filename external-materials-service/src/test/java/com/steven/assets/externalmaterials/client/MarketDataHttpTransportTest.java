package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.service.port.MarketDataTransportPort.TextResponse;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 抽出傳輸層後，標頭、逾時、短 User-Agent 與 cookie 流程必須與原本逐項相同。 */
class MarketDataHttpTransportTest {
    private static final String LONG_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final String URL = "https://fake.invalid/data";
    private final HttpClient http = mock(HttpClient.class);
    private final List<List<String>> commands = new ArrayList<>();
    private final List<Boolean> merged = new ArrayList<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void response() throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(503);
        when(response.body()).thenReturn("內容");
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
    }

    @Test
    void pageRequestKeepsHeadersAndTimeoutAndReturnsStatusUnchanged() throws Exception {
        assertThat(transport("").getPage(URL)).isEqualTo(new TextResponse(503, "內容"));
        assertRequest(Duration.ofSeconds(20), Map.of(
                "User-Agent", List.of(LONG_UA),
                "Accept", List.of("application/json, text/html, */*"),
                "Accept-Language", List.of("zh-TW,zh;q=0.9,en-US;q=0.8,en;q=0.7"),
                "Accept-Encoding", List.of("identity"),
                "Referer", List.of("https://finance.yahoo.com/")));
    }

    @Test
    void explicitRequestAddsOnlyTheGivenHeaders() throws Exception {
        transport("secret").get(URL, Duration.ofSeconds(5), Map.of("Accept", "application/json"));
        assertRequest(Duration.ofSeconds(5), Map.of(
                "User-Agent", List.of(LONG_UA), "Accept", List.of("application/json")));
    }

    @Test
    void finMindSendsTheTrimmedTokenOnlyWhenConfigured() throws Exception {
        transport(" fake-token ").getFinMind(URL, Duration.ofSeconds(15));
        assertRequest(Duration.ofSeconds(15), Map.of(
                "User-Agent", List.of(LONG_UA), "Accept", List.of("application/json"),
                "Accept-Encoding", List.of("identity"), "Authorization", List.of("Bearer fake-token")));
    }

    @Test
    void finMindWithoutTokenSendsNoAuthorization() throws Exception {
        transport(null).getFinMind(URL, Duration.ofSeconds(10));
        assertRequest(Duration.ofSeconds(10), Map.of(
                "User-Agent", List.of(LONG_UA), "Accept", List.of("application/json"),
                "Accept-Encoding", List.of("identity")));
    }

    @Test
    void curlArgumentsKeepShortUserAgentCookieFileAndOrder() throws Exception {
        var transport = transport("");
        transport.fetchYahooChart(URL, true);
        transport.fetchYahooChart(URL, false);
        transport.fetchStockNameList(URL);
        assertThat(transport.fetchYahooCrumb()).isEqualTo("https://query2.finance.yahoo.com/v1/test/getcrumb");
        transport.fetchYahooWithCookie(URL);
        assertThat(commands).containsExactly(
                List.of("-s", "-H", "User-Agent: Mozilla/5.0", URL),
                List.of("-s", "-H", "User-Agent: Mozilla/5.0", URL),
                List.of("-s", "-m", "25", "-A", LONG_UA, URL),
                List.of("-s", "-c", "/tmp/yahoo-cookies.txt", "-A", "Mozilla/5.0", "https://fc.yahoo.com"),
                List.of("-s", "-b", "/tmp/yahoo-cookies.txt", "-A", "Mozilla/5.0",
                        "https://query2.finance.yahoo.com/v1/test/getcrumb"),
                List.of("-s", "-b", "/tmp/yahoo-cookies.txt", "-A", "Mozilla/5.0", URL));
        assertThat(merged).containsExactly(true, false, true, true, true, true);
    }

    private MarketDataHttpTransport transport(String token) {
        return new MarketDataHttpTransport(token, http, (arguments, mergeErrorOutput) -> {
            commands.add(arguments);
            merged.add(mergeErrorOutput);
            return arguments.getLast();
        });
    }

    @SuppressWarnings("unchecked")
    private void assertRequest(Duration timeout, Map<String, List<String>> headers) throws Exception {
        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(request.getValue().method()).isEqualTo("GET");
        assertThat(request.getValue().uri()).hasToString(URL);
        assertThat(request.getValue().timeout()).contains(timeout);
        assertThat(request.getValue().headers().map()).isEqualTo(headers);
    }
}
