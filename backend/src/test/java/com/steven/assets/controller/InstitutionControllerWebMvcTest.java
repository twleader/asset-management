package com.steven.assets.controller;

import com.steven.assets.model.Bank;
import com.steven.assets.model.BrokerEntity;
import com.steven.assets.repository.*;
import com.steven.assets.security.CurrentUserContext;
import com.steven.assets.service.AssetClassifier;
import com.steven.assets.service.InstitutionService;
import com.steven.assets.service.SettingsClassificationResolver;
import com.steven.assets.service.StockMasterService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 以應用程式的 MVC JSON 設定驗證銀行與券商契約；舊前端仍可能送出 keywords。 */
@WebMvcTest(InstitutionController.class)
@Import({InstitutionService.class, GlobalExceptionHandler.class})
@MockitoBean(types = {DepositTypeRepository.class, MarketTypeRepository.class,
        TransitFundTypeRepository.class, AssetClassRepository.class, StockRepository.class, StockMasterService.class,
        AssetClassifier.class, StockStyleRepository.class, BondTermRepository.class,
        SettingsClassificationResolver.class, FundHoldingRepository.class, FundClassOverrideRepository.class,
        AppFeatureRepository.class})
class InstitutionControllerWebMvcTest {
    @Autowired MockMvc mvc;
    @MockitoBean CurrentUserContext currentUser;
    @MockitoBean BankRepository banks;
    @MockitoBean BrokerRepository brokers;

    @BeforeEach
    void adminAndRepositories() {
        when(currentUser.hasUser()).thenReturn(true);
        when(currentUser.isAdmin()).thenReturn(true);
        Bank bank = Bank.builder().id(7L).code("fubon").displayName("原名稱").build();
        BrokerEntity broker = BrokerEntity.builder().id(7L).code("fubon").displayName("原名稱").build();
        when(banks.findById(7L)).thenReturn(Optional.of(bank));
        when(brokers.findById(7L)).thenReturn(Optional.of(broker));
        when(banks.findAllByOrderByDisplayNameAsc()).thenReturn(List.of(bank));
        when(brokers.findAllByOrderByDisplayNameAsc()).thenReturn(List.of(broker));
        when(banks.save(any())).thenAnswer(call -> call.getArgument(0));
        when(brokers.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"banks", "brokers"})
    void listsWithoutKeywords(String resource) throws Exception {
        mvc.perform(get("/api/settings/" + resource)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("fubon"))
                .andExpect(jsonPath("$[0].keywords").doesNotHaveJsonPath());
    }

    @ParameterizedTest
    @ValueSource(strings = {"banks", "brokers"})
    void createsAndUpdatesWithOrWithoutLegacyKeywords(String resource) throws Exception {
        for (String legacy : List.of("", ",\"keywords\":\"富邦,Fubon\"")) {
            expectSaved(post("/api/settings/" + resource),
                    "{\"code\":\"new\",\"displayName\":\"新名稱\"" + legacy + "}", "new");
            expectSaved(put("/api/settings/" + resource + "/7"),
                    "{\"displayName\":\"新名稱\"" + legacy + "}", "fubon");
        }
    }

    private void expectSaved(MockHttpServletRequestBuilder request, String body, String code) throws Exception {
        mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.displayName").value("新名稱"))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.keywords").doesNotHaveJsonPath());
    }
}
