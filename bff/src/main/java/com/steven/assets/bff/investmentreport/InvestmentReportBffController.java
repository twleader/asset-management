package com.steven.assets.bff.investmentreport;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
public class InvestmentReportBffController {
    static final String ARCHIVE_PATH = "/api/srpp/investment-reports";
    private static final String READ_PATH = "/api/bff/investment-reports";
    private static final int MAX_BODY = 2 * 1024 * 1024;
    private final InvestmentReportBffService service;
    private final byte[] archiveToken;

    public InvestmentReportBffController(InvestmentReportBffService service,
                                         @Value("${SRPP_REPORT_ARCHIVE_TOKEN:}") String token) {
        this.service = service;
        this.archiveToken = token.isBlank() ? new byte[0] : token.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping(ARCHIVE_PATH)
    public Mono<ResponseEntity<?>> archive(ServerHttpRequest request) {
        if (!ARCHIVE_PATH.equals(request.getPath().value())) {
            return error(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND");
        }
        var headers = request.getHeaders();
        List<String> credentials = headers.get(InvestmentReportBffService.TOKEN_HEADER);
        if (archiveToken.length == 0 || credentials == null || credentials.size() != 1
                || !MessageDigest.isEqual(archiveToken, credentials.getFirst().getBytes(StandardCharsets.UTF_8))) {
            return error(HttpStatus.UNAUTHORIZED, "ARCHIVE_AUTHENTICATION_FAILED");
        }
        if (request.getURI().getRawQuery() != null) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REPORT");
        }
        if (headers.getContentType() == null || !MediaType.APPLICATION_JSON.includes(headers.getContentType())) {
            return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "REPORT_MEDIA_TYPE");
        }
        if (headers.getContentLength() > MAX_BODY) {
            return error(HttpStatus.PAYLOAD_TOO_LARGE, "REPORT_TOO_LARGE");
        }
        return DataBufferUtils.join(request.getBody(), MAX_BODY)
                .map(buffer -> {
                    try {
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        return bytes;
                    } finally {
                        DataBufferUtils.release(buffer);
                    }
                }).defaultIfEmpty(new byte[0])
                .flatMap(body -> response(service.archive(body)))
                .onErrorResume(DataBufferLimitException.class,
                        ignored -> error(HttpStatus.PAYLOAD_TOO_LARGE, "REPORT_TOO_LARGE"));
    }

    @GetMapping(READ_PATH)
    public Mono<ResponseEntity<?>> list(@RequestParam String date) {
        return response(service.list(date));
    }

    @GetMapping(READ_PATH + "/{id}")
    public Mono<ResponseEntity<?>> detail(@PathVariable long id) {
        return response(service.detail(id));
    }

    private static Mono<ResponseEntity<?>> response(Mono<InvestmentReportBffService.UpstreamResult> result) {
        return result.<ResponseEntity<?>>map(reply -> ResponseEntity.status(reply.status())
                        .contentType(reply.problem() ? MediaType.APPLICATION_PROBLEM_JSON : MediaType.APPLICATION_JSON)
                        .cacheControl(CacheControl.noStore()).body(reply.body()))
                .onErrorResume(ignored -> error(HttpStatus.BAD_GATEWAY, "REPORT_UPSTREAM_UNAVAILABLE"));
    }

    private static Mono<ResponseEntity<?>> error(HttpStatus status, String code) {
        ProblemDetail details = ProblemDetail.forStatus(status);
        details.setTitle(code);
        details.setProperty("code", code);
        return Mono.just(ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore()).body(details));
    }
}
