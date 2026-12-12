package com.steven.assets.service.investmentreport;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface InvestmentReportStore {
    void insertIfAbsent(InvestmentReport.Content content, String contentSha256);
    Optional<InvestmentReport.Entry> findByRunKey(String runKey);
    Optional<InvestmentReport.Entry> findById(long id);
    List<InvestmentReport.Summary> listByDate(LocalDate date);
}
