package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 每一單位外幣折合台幣的同日買賣價，以及來源實際選用的牌價欄位。 */
public record FxRateQuote(LocalDate rateDate, BigDecimal buyRate, BigDecimal sellRate, String quoteBasis) {}
