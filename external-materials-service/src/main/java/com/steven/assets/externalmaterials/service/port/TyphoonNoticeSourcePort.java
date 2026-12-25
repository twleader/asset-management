package com.steven.assets.externalmaterials.service.port;

import java.io.IOException;

/** DGPA「天然災害停止上班及上課情形」公告來源；只取回 HTML，不解析、不寫入。 */
public interface TyphoonNoticeSourcePort {
    /** 回傳公告 HTML；來源回應非 200 時拋出 {@link IllegalStateException}。 */
    String fetchNotice() throws IOException, InterruptedException;
}
