package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.VooCompletedSourceWindow;
import java.io.IOException;

@FunctionalInterface
public interface VooCompletedSourcePort {
    byte[] fetch(String provider, VooCompletedSourceWindow window) throws IOException, InterruptedException;
}
