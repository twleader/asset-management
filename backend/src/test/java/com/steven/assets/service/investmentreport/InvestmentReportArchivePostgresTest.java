package com.steven.assets.service.investmentreport;

import com.steven.assets.controller.InvestmentReportController;
import com.steven.assets.repository.JdbcInvestmentReportStore;
import com.steven.assets.security.CurrentUserContext;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
class InvestmentReportArchivePostgresTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 11);
    private static final String TOKEN = "synthetic-archive-credential";
    private static final String HEADER = "X-SRPP-Report-Archive-Token";
    private static final String ARCHIVE = "/internal/srpp/investment-reports";
    private static final String READ = "/internal/investment-reports";
    @Container private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    private static JdbcTemplate jdbc;
    private static TransactionTemplate transaction;
    private CurrentUserContext user;
    private InvestmentReportService service;
    private MockMvc mvc;

    @BeforeAll static void createSchema() throws Exception {
        var datasource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(datasource);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(datasource));
        String change = new ClassPathResource("db/changelog/changes/v1.176.0-investment-reports.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        jdbc.execute(change);
        jdbc.execute(change);
    }

    @BeforeEach void setup() {
        jdbc.execute("TRUNCATE investment_report");
        user = new CurrentUserContext();
        service = new InvestmentReportService(new JdbcInvestmentReportStore(jdbc), user);
        mvc = MockMvcBuilders.standaloneSetup(new InvestmentReportController(service, TOKEN)).build();
    }

    @Test void sameConcurrentRunReturnsOneCommittedRowAndDifferentMetadataCannotOverwriteIt() throws Exception {
        var entry = new InvestmentReport.Content("daily:2026-12-11:0905:Codex:1000", DATE,
                "TW_MORNING", "Codex", "DAILY", "VERIFIED", "台股早報", "<p>測試</p>", "測試");
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = threads.submit(() -> transaction.execute(ignored -> service.archive(entry)));
            var second = threads.submit(() -> transaction.execute(ignored -> service.archive(entry)));
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(second.get(10, TimeUnit.SECONDS));
        }

        var metadataConflict = new InvestmentReport.Content(entry.runKey(), DATE,
                entry.session(), entry.consumer(), entry.kind(), "INCOMPLETE", entry.title(), entry.html(), entry.text());
        assertThatThrownBy(() -> transaction.execute(ignored -> service.archive(metadataConflict)))
                .isInstanceOfSatisfying(InvestmentReportService.Problem.class,
                        problem -> assertThat(problem.failure()).isEqualTo(InvestmentReportService.Failure.CONFLICT));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM investment_report", Long.class)).isEqualTo(1L);
    }

    @Test void archivesOnlyAuthorizedValidPayloadsAndReturnsOnlyRequestedDateToAdmin() throws Exception {
        String legacyRun = "legacy:" + "b".repeat(64) + ".daily";
        String html = """
                {"runKey":"%s","reportDate":"2026-12-11","session":"TW_NOON","consumer":"Unknown","kind":"DAILY",
                "status":"IMPORTED","title":"台股午報","html":"","text":"保留資料"}
                """.formatted(legacyRun);
        mvc.perform(post(ARCHIVE).contentType(MediaType.APPLICATION_JSON).content(html))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(ARCHIVE).header(HEADER, TOKEN).contentType(MediaType.APPLICATION_JSON)
                        .content(html.replace("\"kind\":\"DAILY\"", "\"kind\":\"DAILY\",\"kind\":\"DAILY\"")))
                .andExpect(status().isBadRequest());
        mvc.perform(post(ARCHIVE).header(HEADER, TOKEN).contentType(MediaType.APPLICATION_JSON).content(html))
                .andExpect(status().isOk()).andExpect(jsonPath("$.runKey").value(legacyRun))
                .andExpect(jsonPath("$.contentSha256").value(org.hamcrest.Matchers.matchesPattern("[a-f0-9]{64}")));

        mvc.perform(get(READ).param("date", DATE.toString())).andExpect(status().isUnauthorized());
        user.setEffectiveUserId(1L);
        user.setRole("USER");
        user.setStatus("ACTIVE");
        mvc.perform(get(READ).param("date", DATE.toString())).andExpect(status().isForbidden());
        user.setRole("ADMIN");
        mvc.perform(get(READ).param("date", "2026-12-10"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(READ).param("date", DATE.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].runKey").value(legacyRun))
                .andExpect(jsonPath("$[0].text").doesNotExist())
                .andExpect(header().string("Cache-Control", "no-store"));

        long id = jdbc.queryForObject("SELECT id FROM investment_report WHERE run_key = ?", Long.class, legacyRun);
        mvc.perform(get(READ + "/" + id))
                .andExpect(status().isOk()).andExpect(jsonPath("$.runKey").value(legacyRun))
                .andExpect(jsonPath("$.text").value("保留資料"));
        mvc.perform(get(READ + "/" + (id + 1))).andExpect(status().isNotFound());
    }
}
