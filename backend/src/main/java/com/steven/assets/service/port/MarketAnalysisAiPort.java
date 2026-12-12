package com.steven.assets.service.port;

import com.fasterxml.jackson.databind.JsonNode;
import com.steven.assets.dto.SrppSettingsDto.AiCapabilities;
import com.steven.assets.dto.SrppSettingsDto.AiResult;
import com.steven.assets.dto.SrppSettingsDto.AiSelection;

/** Fixed-purpose host bridge; no provider URL, shell or arbitrary prompt crosses this boundary. */
public interface MarketAnalysisAiPort {
    AiCapabilities capabilities();
    AiResult analyzeMarket(JsonNode market, AiSelection selection);
}
