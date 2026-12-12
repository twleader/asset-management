package com.steven.assets.bff.investmentreport;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.bff.security.AuthConstants;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

@Service
public class InvestmentReportBffService {
    static final String TOKEN_HEADER = "X-SRPP-Report-Archive-Token";
    private static final String INTERNAL_READ = "/internal/investment-reports";
    private static final TypeReference<List<InvestmentReportListing.Summary>> SUMMARY_LIST = new TypeReference<>() {};
    private final WebClient business;
    private final ObjectMapper json;
    private final String token;

    public InvestmentReportBffService(@Qualifier("businessServicesClient") WebClient business, ObjectMapper json,
                                      @Value("${SRPP_REPORT_ARCHIVE_TOKEN:}") String token) {
        this.business = business;
        this.json = json;
        this.token = token;
    }

    public Mono<UpstreamResult> archive(byte[] body) {
        return relay(business.post().uri("/internal/srpp/investment-reports")
                .header(TOKEN_HEADER, token).contentType(MediaType.APPLICATION_JSON).bodyValue(body))
                .contextWrite(context -> context.delete(AuthConstants.CTX_IDENTITY));
    }

    public Mono<UpstreamResult> list(String date) {
        return relay(business.get().uri(builder -> builder.path(INTERNAL_READ).queryParam("date", date).build()))
                .map(reply -> reply.status() == 200 ? group(reply) : reply);
    }

    public Mono<UpstreamResult> detail(long id) {
        return relay(business.get().uri(INTERNAL_READ + "/{id}", id));
    }

    private UpstreamResult group(UpstreamResult reply) {
        if (reply.problem()) {
            throw new IllegalStateException("Unexpected report list content type");
        }
        try {
            var summaries = json.readValue(reply.body(), SUMMARY_LIST);
            var listing = InvestmentReportListing.from(summaries);
            return new UpstreamResult(reply.status(), false, json.writeValueAsBytes(listing));
        } catch (IOException ignored) {
            throw new IllegalStateException("Invalid report summary list");
        }
    }

    private static Mono<UpstreamResult> relay(WebClient.RequestHeadersSpec<?> request) {
        return request.exchangeToMono(response -> {
            MediaType type = response.headers().contentType().orElse(null);
            boolean problem = type != null && MediaType.APPLICATION_PROBLEM_JSON.includes(type);
            if (type == null || (!MediaType.APPLICATION_JSON.includes(type) && !problem)) {
                return Mono.error(new IllegalStateException("Unexpected report content type"));
            }
            return response.bodyToMono(byte[].class)
                    .map(bytes -> new UpstreamResult(response.statusCode().value(), problem, bytes))
                    .switchIfEmpty(Mono.error(new IllegalStateException("Missing report response body")));
        }).timeout(Duration.ofSeconds(15));
    }

    record UpstreamResult(int status, boolean problem, byte[] body) {
        UpstreamResult {
            body = body.clone();
        }

        @Override
        public byte[] body() {
            return body.clone();
        }
    }
}
