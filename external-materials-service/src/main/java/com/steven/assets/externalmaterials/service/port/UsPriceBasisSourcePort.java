package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Request;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Source;
import java.io.IOException;

@FunctionalInterface
public interface UsPriceBasisSourcePort {
    Source fetch(Request request) throws IOException, InterruptedException;
}
