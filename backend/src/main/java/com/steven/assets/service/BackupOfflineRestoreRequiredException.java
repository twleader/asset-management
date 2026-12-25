package com.steven.assets.service;

/** 備份早於時間欄位轉換（v1.182.0），或無法確認先後，不可在服務運行中還原。 */
public final class BackupOfflineRestoreRequiredException extends RuntimeException {
    public BackupOfflineRestoreRequiredException() {
        super("這份備份早於時間欄位改為含時區的版本，或無法確認備份時間，不能線上還原；"
                + "請停止各服務後改用離線還原。未建立自救點、未下載、未執行 pg_restore。", null, false, false);
    }
}
