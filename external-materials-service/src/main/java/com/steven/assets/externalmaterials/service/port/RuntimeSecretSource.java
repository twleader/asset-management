package com.steven.assets.externalmaterials.service.port;

import java.util.List;

/** 執行期才讀得到、需要在錯誤內容中遮蔽的字串；僅供遮蔽，不得寫入日誌、例外訊息或回應。 */
public interface RuntimeSecretSource {
    List<String> currentSecrets();
}
