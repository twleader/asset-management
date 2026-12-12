package com.steven.assets.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.service.investmentreport.InvestmentReport;
import com.steven.assets.service.investmentreport.InvestmentReportService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InvestmentReportController {
    private static final String ARCHIVE_PATH = "/internal/srpp/investment-reports";
    private static final String READ_PATH = "/internal/investment-reports";
    private static final String TOKEN_HEADER = "X-SRPP-Report-Archive-Token";
    private static final int MAX_BODY = 2 * 1024 * 1024;
    private static final List<String> FIELDS = List.of(
            "runKey", "reportDate", "session", "consumer", "kind", "status", "title", "html", "text");
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final InvestmentReportService service;
    private final byte[] token;

    public InvestmentReportController(InvestmentReportService service,
                                      @Value("${SRPP_REPORT_ARCHIVE_TOKEN:}") String token) {
        this.service = service;
        this.token = token.isBlank() ? new byte[0] : token.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping(ARCHIVE_PATH)
    public ResponseEntity<?> archive(HttpServletRequest request) {
        if (!ARCHIVE_PATH.equals(request.getRequestURI())) {
            return problem(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND");
        }
        List<String> credentials = Collections.list(request.getHeaders(TOKEN_HEADER));
        if (token.length == 0 || credentials.size() != 1
                || !MessageDigest.isEqual(token, credentials.getFirst().getBytes(StandardCharsets.UTF_8))) {
            return problem(HttpStatus.UNAUTHORIZED, "ARCHIVE_AUTHENTICATION_FAILED");
        }
        if (request.getQueryString() != null) {
            return problem(HttpStatus.BAD_REQUEST, "INVALID_REPORT");
        }
        if (!isJson(request.getContentType())) {
            return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "REPORT_MEDIA_TYPE");
        }
        if (request.getContentLengthLong() > MAX_BODY) {
            return problem(HttpStatus.PAYLOAD_TOO_LARGE, "REPORT_TOO_LARGE");
        }

        InvestmentReport.Content report;
        try {
            byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
            if (body.length > MAX_BODY) {
                return problem(HttpStatus.PAYLOAD_TOO_LARGE, "REPORT_TOO_LARGE");
            }
            report = parse(body);
        } catch (IOException | DateTimeParseException failure) {
            return problem(HttpStatus.BAD_REQUEST, "INVALID_REPORT");
        }
        return noStore(service.archive(report));
    }

    @GetMapping(READ_PATH)
    public ResponseEntity<List<InvestmentReport.Summary>> list(@RequestParam String date) {
        return noStore(service.list(parseDate(date)));
    }

    @GetMapping(READ_PATH + "/{id}")
    public ResponseEntity<ReportDetail> detail(@PathVariable long id) {
        var entry = service.detail(id);
        return noStore(new ReportDetail(entry.summary(), entry.html(), entry.text()));
    }

    @ExceptionHandler(InvestmentReportService.Problem.class)
    public ResponseEntity<ProblemDetail> archiveProblem(InvestmentReportService.Problem error) {
        return switch (error.failure()) {
            case INVALID -> problem(HttpStatus.BAD_REQUEST, "INVALID_REPORT");
            case CONFLICT -> problem(HttpStatus.CONFLICT, "REPORT_RUN_CONFLICT");
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED");
            case FORBIDDEN -> problem(HttpStatus.FORBIDDEN, "ADMIN_REQUIRED");
            case NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND");
        };
    }

    private static InvestmentReport.Content parse(byte[] body) throws IOException {
        String utf8 = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        JsonNode payload = JSON.readTree(utf8);
        if (payload == null || !payload.isObject() || payload.size() != FIELDS.size()
                || FIELDS.stream().anyMatch(field -> !payload.path(field).isTextual())) {
            throw new InvestmentReportService.Problem(InvestmentReportService.Failure.INVALID);
        }
        return new InvestmentReport.Content(payload.get("runKey").textValue(), parseDate(payload.get("reportDate").textValue()),
                payload.get("session").textValue(), payload.get("consumer").textValue(), payload.get("kind").textValue(),
                payload.get("status").textValue(), payload.get("title").textValue(), payload.get("html").textValue(),
                payload.get("text").textValue());
    }

    private static LocalDate parseDate(String input) {
        try {
            if (input != null && input.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                return LocalDate.parse(input);
            }
        } catch (DateTimeParseException ignored) {
            // Use a protocol error that carries no caller-controlled text.
        }
        throw new InvestmentReportService.Problem(InvestmentReportService.Failure.INVALID);
    }

    private static boolean isJson(String value) {
        try {
            return value != null && MediaType.APPLICATION_JSON.includes(MediaType.parseMediaType(value));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code) {
        ProblemDetail details = ProblemDetail.forStatus(status);
        details.setTitle(code);
        details.setProperty("code", code);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore()).body(details);
    }

    public record ReportDetail(@JsonUnwrapped InvestmentReport.Summary metadata, String html, String text) {}
}
