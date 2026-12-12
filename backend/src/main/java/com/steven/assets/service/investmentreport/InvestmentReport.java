package com.steven.assets.service.investmentreport;

import java.time.Instant;
import java.time.LocalDate;

public final class InvestmentReport {
    private InvestmentReport() {}

    public record Content(String runKey, LocalDate reportDate, String session, String consumer,
                          String kind, String status, String title, String html, String text) {}

    public record Summary(long id, String runKey, LocalDate reportDate, String session, String consumer,
                          String kind, String status, String title, Instant createdAt, String contentSha256) {}

    public record Entry(Summary summary, String html, String text) {
        public Content content() {
            return new Content(summary.runKey(), summary.reportDate(), summary.session(), summary.consumer(),
                    summary.kind(), summary.status(), summary.title(), html, text);
        }
    }

    public record Receipt(long id, String runKey, String contentSha256) {}
}
