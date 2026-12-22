package com.steven.assets.controller;

import com.steven.assets.service.FubonLentHoldingService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FubonLentHoldingControllerTest {
    private static final String LOANS = "/api/snapshots/24/fubon-lent-holdings";
    private final FubonLentHoldingService service = mock(FubonLentHoldingService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
                    new FubonLentHoldingController(service), new UnrelatedController())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void unreadableLoanBodyReturnsBadRequestWithoutCallingService() throws Exception {
        mvc.perform(put(LOANS).contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("無法讀取出借餘額登錄資料"));
        verifyNoInteractions(service);
    }

    @Test
    void confirmationConflictUsesGlobalConflictMapping() throws Exception {
        when(service.confirm(eq(24L), any())).thenThrow(new FubonLentHoldingService.Conflict("出借餘額已更新"));
        mvc.perform(put(LOANS).contentType(MediaType.APPLICATION_JSON).content("""
                {"brokerId":5,"stockCode":"00912B","lentShares":3000,"undeductedShares":0,"expectedCashShares":2000,"expectedRevision":0}
                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("出借餘額已更新"));
    }

    @Test
    void unreadableBodyOnUnrelatedEndpointRetainsExistingGlobalFallback() throws Exception {
        mvc.perform(put("/unrelated-test-route").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isInternalServerError());
    }

    @RestController
    static class UnrelatedController {
        @PutMapping("/unrelated-test-route")
        public void update(@RequestBody Map<String, Object> request) {}
    }
}
