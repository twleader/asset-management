package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.service.port.TxNightReportSourcePort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

/** 期交所台指期夜盤行情表抓取。 */
@Component
public class TxNightReportClient implements TxNightReportSourcePort {
    static final URI SOURCE = URI.create(
            "https://www.taifex.com.tw/cht/3/futDailyMarketExcel?marketCode=1&commodity_id=TX");
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private final HttpRequest request;

    @Autowired
    public TxNightReportClient() {
        this(SOURCE, REQUEST_TIMEOUT);
    }

    TxNightReportClient(URI source, Duration requestTimeout) {
        this.request = HttpRequest.newBuilder(source).timeout(requestTimeout).build();
    }

    @Override
    public Optional<String> fetchReport() throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        return response.statusCode() == 200 ? Optional.of(response.body()) : Optional.empty();
    }
}
