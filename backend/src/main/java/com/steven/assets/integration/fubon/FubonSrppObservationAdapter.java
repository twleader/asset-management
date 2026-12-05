package com.steven.assets.integration.fubon;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.service.fubon.FubonSrppObservationPort;
import com.steven.assets.srpp.SrppJcs;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.codec.CodecException;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/** Exact token-protected official read endpoint; no broker SDK/write API is reachable. */
@Slf4j
@Component
public class FubonSrppObservationAdapter implements FubonSrppObservationPort {
    private final WebClient client;
    private final FubonConfigState config;
    private final Duration timeout;

    public FubonSrppObservationAdapter(
            @Value("${fubon.base-url:http://fubon-broker-service:8080}") String url,
            FubonConfigState config, @Value("${fubon.timeout:30s}") Duration timeout) {
        this.client = WebClient.builder().baseUrl(url)
                .codecs(c -> c.defaultCodecs().maxInMemorySize(8 * 1024 * 1024)).build();
        this.config = config;
        this.timeout = timeout;
    }

    @Override
    public ObjectNode observe() {
        var gate = config.snapshot();
        if (gate.state() != FubonConfigState.State.READY) {
            throw new Unavailable(FailureCode.UPSTREAM_CONFIGURATION_UNAVAILABLE);
        }
        ObjectNode result;
        try {
            result = client.post().uri("/internal/orders/read")
                    .header("X-Internal-Service-Token", gate.token())
                    .retrieve().bodyToMono(ObjectNode.class).timeout(timeout).block();
        } catch (RuntimeException failure) {
            FailureCode code = classify(failure);
            log.warn("Fubon official order read failed failureCode={}", code);
            throw new Unavailable(code);
        }
        if (result == null) throw new Unavailable(FailureCode.UPSTREAM_ORDER_RESPONSE_INVALID);
        return result;
    }

    static FailureCode classify(RuntimeException failure) {
        if (failure instanceof WebClientResponseException http) {
            return switch (http.getStatusCode().value()) {
                case 401, 403 -> FailureCode.UPSTREAM_AUTHORIZATION_DENIED;
                case 408, 504 -> FailureCode.UPSTREAM_TIMEOUT;
                default -> brokerReason(http.getResponseBodyAsString());
            };
        }
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 8; depth++, cause = cause.getCause()) {
            if (cause instanceof TimeoutException || cause instanceof SocketTimeoutException
                    || cause instanceof io.netty.handler.timeout.TimeoutException
                    || cause instanceof io.netty.channel.ConnectTimeoutException) {
                return FailureCode.UPSTREAM_TIMEOUT;
            }
        }
        if (failure instanceof WebClientRequestException) return FailureCode.UPSTREAM_TRANSPORT_FAILED;
        if (failure instanceof CodecException) return FailureCode.UPSTREAM_ORDER_RESPONSE_INVALID;
        return FailureCode.UPSTREAM_UNAVAILABLE;
    }

    private static FailureCode brokerReason(String response) {
        try {
            var reason = SrppJcs.parseStrict(response).path("detail").path("reason");
            if (!reason.isTextual()) return FailureCode.UPSTREAM_UNAVAILABLE;
            return switch (reason.textValue()) {
                case "ORDER_RESULTS_TIMEOUT", "ACCOUNTING_TIMEOUT", "SESSION_TIMEOUT", "LOGIN_TIMEOUT",
                     "REALTIME_INIT_TIMEOUT" -> FailureCode.UPSTREAM_TIMEOUT;
                case "AUTH_SESSION_INVALID", "SDK_LOGIN_FAILED" -> FailureCode.UPSTREAM_SESSION_UNAVAILABLE;
                case "ORDER_PORTFOLIO_ACCOUNT_MISMATCH", "WRONG_SOURCE_ACCOUNT", "WRONG_SOURCE_BRANCH",
                     "INVALID_ACCOUNT_LIST", "INVALID_STOCK_ACCOUNT", "INVALID_ACCOUNT_SELECTOR",
                     "ACCOUNT_SELECTOR_NOT_UNIQUE", "STOCK_ACCOUNT_NOT_UNIQUE" -> FailureCode.UPSTREAM_ACCOUNT_UNVERIFIED;
                case "QUERY_DATE_ROLLOVER", "STALE_SOURCE_DATE" -> FailureCode.UPSTREAM_SOURCE_STALE;
                case "INVALID_SOURCE_DATE" -> FailureCode.UPSTREAM_SOURCE_DATE_INVALID;
                case "ORDER_RESULTS_FAILED", "ORDER_RESULTS_UNAVAILABLE", "ACCOUNTING_API_UNAVAILABLE" ->
                        FailureCode.UPSTREAM_ORDER_RESPONSE_UNAVAILABLE;
                case "ORDER_RESULTS_DATA_INVALID", "ORDER_NATIVE_FIELD_INVALID", "DUPLICATE_ORDER_ID",
                     "INVALID_STOCK_CODE", "INVALID_ORDER_ID", "INVALID_SEQUENCE", "UNSUPPORTED_ORDER_TYPE",
                     "ORDER_STATUS_UNVERIFIED", "ORDER_QUANTITY_INVALID", "ORDER_UNIT_INVALID",
                     "ORDER_STATUS_QUANTITY_MISMATCH", "ORDER_TIME_INVALID", "ACCOUNTING_DATA_NOT_LIST",
                     "ONE_SIDED_EMPTY", "IDENTITY_SET_MISMATCH", "UNSUPPORTED_POSITION_TYPE",
                     "QUANTITY_MISMATCH", "EMPTY_NOT_PROVEN", "MISSING_RAW_IDENTITY", "MISSING_ORDER_TYPE" ->
                        FailureCode.UPSTREAM_ORDER_RESPONSE_INVALID;
                case "ORDER_RESULTS_TRANSPORT_FAILED", "ACCOUNTING_TRANSPORT_FAILED" ->
                        FailureCode.UPSTREAM_TRANSPORT_FAILED;
                case "DISABLED", "MISCONFIGURED", "RUNTIME_MISCONFIGURED" ->
                        FailureCode.UPSTREAM_CONFIGURATION_UNAVAILABLE;
                default -> FailureCode.UPSTREAM_UNAVAILABLE;
            };
        } catch (IllegalArgumentException invalid) {
            return FailureCode.UPSTREAM_UNAVAILABLE;
        }
    }
}
