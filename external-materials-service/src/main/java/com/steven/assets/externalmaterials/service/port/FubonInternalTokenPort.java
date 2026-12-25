package com.steven.assets.externalmaterials.service.port;

/** 內部端點的共用權杖比對；權杖值只留在實作端，不對外提供。 */
public interface FubonInternalTokenPort {
    /** 讀取一次目前設定，後續判斷都以同一份內容為準。 */
    Check currentCheck();

    interface Check {
        /** 為空表示設定可用；其餘為不含敏感資訊的原因。 */
        String unavailableReason();

        /** 以固定時間比對來訪權杖；僅在設定可用時呼叫。 */
        boolean matches(String presentedToken);
    }
}
