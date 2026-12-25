package com.steven.assets.externalmaterials.controller;

import com.steven.assets.externalmaterials.config.TreasuryYieldAdminFilter;
import com.steven.assets.externalmaterials.service.TreasuryYieldService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TreasuryYieldControllerSecurityTest {

    private static final String TOKEN = "test-only-treasury-service-token";

    private final TreasuryYieldService service = new TreasuryYieldService(year -> List.of());
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new TreasuryYieldController(service))
            .addFilters(new TreasuryYieldAdminFilter(TOKEN))
            .build();

    @Test
    void anonymous是401() throws Exception {
        mvc.perform(get("/internal/macro/treasury-yield").param("year", "2026"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 偽造admin角色但沒有serviceToken仍是401() throws Exception {
        mvc.perform(get("/internal/macro/treasury-yield").param("year", "2026")
                        .header("X-User-Role", "ADMIN"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 錯誤serviceToken是403() throws Exception {
        mvc.perform(get("/internal/macro/treasury-yield").param("year", "2026")
                        .header("X-Internal-Service-Token", "forged")
                        .header("X-User-Role", "ADMIN"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 正確serviceToken但非admin仍是403() throws Exception {
        mvc.perform(get("/internal/macro/treasury-yield").param("year", "2026")
                        .header("X-Internal-Service-Token", TOKEN)
                        .header("X-User-Role", "USER"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 正確serviceToken加admin可查詢() throws Exception {
        mvc.perform(get("/internal/macro/treasury-yield").param("year", "2026")
                        .header("X-Internal-Service-Token", TOKEN)
                        .header("X-User-Role", "ADMIN"))
                .andExpect(status().isOk());
    }
}
