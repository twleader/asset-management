package com.steven.assets.service.port;

import java.time.Duration;
import java.util.Optional;

/** 盤前證據封存。儲存層錯誤原樣拋出，由呼叫端決定降級。 */
public interface OvernightEvidenceStorePort {
    boolean exists(String key);
    Optional<String> find(String key);
    /** 首次寫入優先：key 已存在時不覆寫。 */
    void putIfAbsent(String key, String json, Duration ttl);
}
