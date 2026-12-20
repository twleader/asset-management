package com.steven.assets.externalmaterials.service.port;

/** The consumer only starts after the flags, configured symbol and shared token all pass. */
public interface TaiexStreamStatus {
    boolean isRunning();
}
