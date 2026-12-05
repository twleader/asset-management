package com.steven.assets.service.fubon;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** Called solely by the gated background observer, never a report request/capture. */
public interface FubonSrppObservationPort {
    ObjectNode observe();

    enum FailureCode {
        UPSTREAM_AUTHORIZATION_DENIED,
        UPSTREAM_TIMEOUT,
        UPSTREAM_SESSION_UNAVAILABLE,
        UPSTREAM_ACCOUNT_UNVERIFIED,
        UPSTREAM_SOURCE_STALE,
        UPSTREAM_SOURCE_DATE_INVALID,
        UPSTREAM_ORDER_RESPONSE_UNAVAILABLE,
        UPSTREAM_ORDER_RESPONSE_INVALID,
        UPSTREAM_TRANSPORT_FAILED,
        UPSTREAM_CONFIGURATION_UNAVAILABLE,
        UPSTREAM_UNAVAILABLE,
        LOCAL_VALIDATION_FAILED
    }

    final class Unavailable extends IllegalStateException {
        private final FailureCode code;

        public Unavailable(FailureCode code) {
            super("FUBON_ORDER_QUERY_UNAVAILABLE");
            this.code = java.util.Objects.requireNonNull(code);
        }

        public FailureCode code() {
            return code;
        }
    }
}
