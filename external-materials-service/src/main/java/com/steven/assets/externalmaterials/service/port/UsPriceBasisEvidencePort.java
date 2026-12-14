package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Attempt;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.CashRecord;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Receipt;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public interface UsPriceBasisEvidencePort {
    boolean verified(String symbol, LocalDate date);
    List<CashRecord> cashRecords(String symbol, LocalDate after, LocalDate through, Instant cutoff);
    void append(Attempt attempt, List<Receipt> receipts, Instant at, String status, String evidence);
}
