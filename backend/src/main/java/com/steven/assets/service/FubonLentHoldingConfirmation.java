package com.steven.assets.service;

import com.steven.assets.model.FubonLentHolding;

import java.time.Instant;

/** Derives the loan state from current cash shares and applies transitions while the caller holds the snapshot lock. */
public final class FubonLentHoldingConfirmation {
    private FubonLentHoldingConfirmation() {}

    /** 目前現股對應的有效狀態。countedLentShares 是加在現股之上的出借，已含於現股的部分不重複計入。 */
    public record State(boolean requiresReconfirmation, long referenceCashShares,
                        long undeductedShares, long countedLentShares) {}

    /** 出借狀態的唯一判定。currentCashShares 為 null 表示現股無法核對。 */
    public static State resolve(FubonLentHolding holding, Long currentCashShares) {
        long lent = holding.getLentShares();
        long reference = holding.getReferenceCashShares();
        long undeducted = holding.getUndeductedShares();
        if (!holding.isRequiresReconfirmation() && currentCashShares != null) {
            if (currentCashShares == reference) return new State(false, reference, undeducted, lent - undeducted);
            if (undeducted > 0 && currentCashShares == reference - undeducted) {
                return new State(false, currentCashShares, 0, lent);
            }
        }
        return new State(true, reference, undeducted, 0);
    }

    public static void confirm(FubonLentHolding holding, long lentShares, long cashShares,
                               long undeductedShares, Instant confirmedAt) {
        holding.replaceConfirmation(lentShares, cashShares, undeductedShares, confirmedAt,
                holding.getRevision() + 1, false);
    }

    /** 自動同步後保存狀態變化。券商扣除全部待扣股數時改用新基準，其他變動需重新核對。 */
    public static void observeCashShares(FubonLentHolding holding, long cashShares) {
        if (holding.isRequiresReconfirmation() || cashShares == holding.getReferenceCashShares()) return;
        State state = resolve(holding, cashShares);
        holding.replaceConfirmation(holding.getLentShares(), state.referenceCashShares(), state.undeductedShares(),
                holding.getConfirmedAt(), holding.getRevision() + 1, state.requiresReconfirmation());
    }
}
