package com.steven.assets.common.finance;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class StandaloneQuarterTest {

    @Test
    void firstQuarterReturnsCumulativeAndIgnoresPrevious() {
        assertEquals(bd("1.20"), StandaloneQuarter.value(1, bd("1.20"), null));
        assertEquals(bd("3.00"), StandaloneQuarter.value(1, bd("3.00"), bd("99.00")));
    }

    @Test
    void laterQuartersSubtractPreviousCumulativeWithoutRounding() {
        assertEquals(bd("0.80"), StandaloneQuarter.value(2, bd("2.00"), bd("1.20")));
        assertEquals(bd("2.00"), StandaloneQuarter.value(2, bd("5.00"), bd("3.00")));
        assertEquals(bd("0.123456789"), StandaloneQuarter.value(3, bd("1.123456789"), bd("1")));
        assertEquals(bd("-4.00"), StandaloneQuarter.value(4, bd("5.00"), bd("9.00")));
    }

    @Test
    void missingPreviousMustNotTreatCumulativeAsStandalone() {
        assertNull(StandaloneQuarter.value(2, bd("5.00"), null));
        assertNull(StandaloneQuarter.value(3, bd("3.00"), null));
        assertNull(StandaloneQuarter.value(4, bd("3.00"), null));
    }

    @Test
    void missingCumulativeOrInvalidQuarterReturnsNull() {
        assertNull(StandaloneQuarter.value(1, null, null));
        assertNull(StandaloneQuarter.value(3, null, bd("1.00")));
        assertNull(StandaloneQuarter.value(0, bd("1.00"), bd("1.00")));
        assertNull(StandaloneQuarter.value(5, bd("1.00"), bd("1.00")));
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }
}
