package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.UUID;

/** Internal, credential-free request identities and persisted facts for US completed prices. */
public final class UsPriceBasisData {
    private UsPriceBasisData() {}

    public record Request(String provider, String symbol, LocalDate target, boolean etf) {
        private static final ZoneId NY = ZoneId.of("America/New_York");

        public Request {
            if (symbol == null || !symbol.matches("[A-Z0-9][A-Z0-9.-]{0,19}")) {
                throw new IllegalArgumentException("US_PRICE_BASIS_SYMBOL_INVALID");
            }
        }

        public LocalDate start() {
            return switch (provider) {
                case "YAHOO" -> target.minusYears(2);
                case "NASDAQ" -> target.minusDays(1);
                case "FINMIND" -> target;
                default -> throw new IllegalArgumentException("US_PRICE_BASIS_PROVIDER_INVALID");
            };
        }

        public String url() {
            return switch (provider) {
                case "YAHOO" -> "https://query2.finance.yahoo.com/v8/finance/chart/" + symbol
                        + "?period1=" + start().atStartOfDay(NY).toEpochSecond()
                        + "&period2=" + target.plusDays(1).atStartOfDay(NY).toEpochSecond()
                        + "&interval=1d&events=div%2Csplits%2CcapitalGains&includeAdjustedClose=true";
                case "NASDAQ" -> "https://api.nasdaq.com/api/quote/" + symbol + "/historical?assetclass="
                        + (etf ? "etf" : "stocks") + "&fromdate=" + start() + "&todate=" + target + "&limit=10";
                case "FINMIND" -> "https://api.finmindtrade.com/api/v4/data?dataset=USStockPrice&data_id=" + symbol
                        + "&start_date=" + target + "&end_date=" + target;
                default -> throw new IllegalArgumentException("US_PRICE_BASIS_PROVIDER_INVALID");
            };
        }
    }

    public record Source(int status, byte[] body) {}
    public record CashRecord(long id, LocalDate date, BigDecimal cash, BigDecimal stock,
                             String source, long snapshotId, String snapshotHash, boolean qualified,
                             BigDecimal snapshotCash) {}
    public record Receipt(String provider, Instant capturedAt, String json, String hash, byte[] body) {}
    public record Attempt(UUID id, String symbol, LocalDate date) {}

    public static String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
