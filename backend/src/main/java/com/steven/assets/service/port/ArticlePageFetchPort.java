package com.steven.assets.service.port;

import java.util.Optional;

/** 讀取新聞原文頁面。任何失敗或非 2xx 一律回空，不拋例外。 */
public interface ArticlePageFetchPort {
    Optional<String> fetch(String url);
}
