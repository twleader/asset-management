package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.service.port.TyphoonNoticeSourcePort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** DGPA 天然災害停止上班及上課公告抓取。 */
@Component
public class TyphoonNoticeClient implements TyphoonNoticeSourcePort {
    static final URI SOURCE = URI.create("https://www.dgpa.gov.tw/typh/daily/nds.html");
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    // DGPA 為 .gov.tw 站，短 UA 即可（比照全站對外抓取慣例，避免長 Chrome UA 被部分 WAF 阻擋）。
    private static final String UA = "Mozilla/5.0";

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final HttpRequest request;

    @Autowired
    public TyphoonNoticeClient() {
        this(SOURCE, REQUEST_TIMEOUT);
    }

    TyphoonNoticeClient(URI source, Duration requestTimeout) {
        this.request = HttpRequest.newBuilder(source).timeout(requestTimeout)
                .header("User-Agent", UA).header("Accept", "text/html").GET().build();
    }

    @Override
    public String fetchNotice() throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(
                request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) throw new IllegalStateException("DGPA HTTP " + response.statusCode());
        return response.body();
    }
}
