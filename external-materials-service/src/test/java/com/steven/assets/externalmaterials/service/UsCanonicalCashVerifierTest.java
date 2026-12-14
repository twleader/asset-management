package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.CashRecord;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UsCanonicalCashVerifierTest {
    private static final LocalDate D = LocalDate.parse("2026-12-11");
    private static final String SOURCE = "Yahoo Finance (nominal from verified splits)";
    private static final String HASH = "a".repeat(64);

    @Test
    void verifiesTotalsAcrossSameDayComponentsWithoutRounding() {
        var result = UsCanonicalCashVerifier.verify(List.of(cash(2, 80, "0.4000"), cash(3, 80, "0.0084")));
        assertThat(result).containsExactly(new UsPriceBasisProof.CashEvent(D, new BigDecimal("0.4084"), SOURCE));
    }

    @Test
    void rejectsConflictsMissingSourcesAndStockEvents() {
        var row = cash(1, 80, "0.4084");
        for (var input : List.of(List.of(row, row), List.of(row, cash(2, 81, "0.1")),
                List.of(cash(1, 80, "0.408")), List.of(cash(1, 0, "0.4084")),
                List.of(new CashRecord(1, D, row.cash(), BigDecimal.ZERO, SOURCE, 1, HASH, false, row.cash())),
                List.of(new CashRecord(1, D, row.cash(), BigDecimal.ONE, SOURCE, 1, HASH, true, row.cash())),
                List.of(new CashRecord(1, D, row.cash(), BigDecimal.ZERO, "MISSING", 1, HASH, true, row.cash())))) {
            assertThatThrownBy(() -> UsCanonicalCashVerifier.verify(input))
                    .isInstanceOf(UsPriceBasisProof.Rejected.class);
        }
    }

    private static CashRecord cash(long id, long snapshotId, String amount) {
        return new CashRecord(id, D, new BigDecimal(amount), BigDecimal.ZERO, SOURCE, snapshotId,
                HASH, true, new BigDecimal("0.4084"));
    }
}
