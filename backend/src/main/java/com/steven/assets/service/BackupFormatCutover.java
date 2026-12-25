package com.steven.assets.service;

import java.time.Instant;
import java.util.Optional;

/** 時間欄位改為含時區（v1.182.0）在目前資料庫的執行時刻，用來判斷備份檔是否為舊格式。 */
public interface BackupFormatCutover {
    /** 查無執行紀錄時回 empty。 */
    Optional<Instant> timestampsConvertedAt();
}
