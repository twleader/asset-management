package com.steven.assets.externalmaterials.service;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Vendors may publish a completed session after 18:00 ET. Each producer owns its own single-flight guard. */
@Service
@RequiredArgsConstructor
class UsCompletedEvidenceRetry {
    private final VooCompletedEvidenceProducer voo;
    private final UsPriceBasisProducer holdings;

    @Scheduled(cron = "0 40 8,11 * * MON-FRI", zone = "Asia/Taipei")
    @Scheduled(cron = "0 15 13 * * MON-FRI", zone = "Asia/Taipei")
    void retryMissing() {
        voo.requestRetry();
        holdings.requestCapture();
    }
}
