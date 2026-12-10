package com.steven.assets.service;

import com.steven.assets.model.FubonLentHolding;

import java.time.Instant;

/** Applies loan confirmation transitions while the caller holds the owning snapshot lock. */
public final class FubonLentHoldingConfirmation {
    private FubonLentHoldingConfirmation() {}

    public static void confirm(FubonLentHolding holding, long lentShares, long cashShares, Instant confirmedAt) {
        holding.replaceConfirmation(lentShares, cashShares, confirmedAt, holding.getRevision() + 1, false);
    }

    public static void observeCashShares(FubonLentHolding holding, long cashShares) {
        if (!holding.isRequiresReconfirmation() && cashShares != holding.getReferenceCashShares()) {
            holding.replaceConfirmation(holding.getLentShares(), holding.getReferenceCashShares(),
                    holding.getConfirmedAt(), holding.getRevision() + 1, true);
        }
    }
}
