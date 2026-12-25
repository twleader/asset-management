package com.steven.assets.service.srpp.report;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 仍被外部狀態引用、不得刪除的報告 package。 */
public interface SrppReportReferencedRuns {
    /** 空值代表無法完整取得；呼叫端不得視為「沒有引用」。 */
    Optional<Set<UUID>> read();
}
