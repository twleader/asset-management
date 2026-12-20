package com.steven.assets.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** 一單位 base 折合的 quote 金額。牌價和換算結果僅供查詢。 */
public record ExchangeRatePairDto(String base, String quote, String basis, boolean derived,
                                  List<Rate> rates, Stats stats) {
    public ExchangeRatePairDto {
        rates = List.copyOf(rates);
    }

    public record Rate(@JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate rateDate,
                       BigDecimal buyRate, BigDecimal sellRate, BigDecimal midRate, BigDecimal spread) {}

    public record Stats(BigDecimal max, @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate maxDate,
                        BigDecimal min, @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate minDate,
                        BigDecimal avg, BigDecimal range) {}

    public record Backfill(Map<String, Integer> counts) {
        public Backfill {
            counts = Map.copyOf(counts);
        }
    }
}
