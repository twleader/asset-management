package com.steven.assets.externalmaterials.service.port;

import java.io.IOException;
import java.util.Optional;

/** 期交所台指期夜盤報表來源；只取回 HTML，不解析、不寫入。 */
public interface TxNightReportSourcePort {
    /** 回傳報表 HTML；來源回應非 200 時為空。 */
    Optional<String> fetchReport() throws IOException, InterruptedException;
}
