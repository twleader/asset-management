package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.NewsRow;
import java.util.List;

/** 新聞來源。 */
public interface NewsSourcePort {
    List<NewsRow> fetchAll();
}
