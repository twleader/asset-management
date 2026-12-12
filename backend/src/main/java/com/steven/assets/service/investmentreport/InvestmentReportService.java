package com.steven.assets.service.investmentreport;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import com.steven.assets.security.CurrentUserContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InvestmentReportService {
    private static final Pattern RUN_KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}");
    private static final Pattern HISTORY_KEY = Pattern.compile("legacy:[a-f0-9]{64}\\.(?:daily|appendix)");
    private static final Set<String> SESSIONS = Set.of("TW_MORNING", "TW_NOON", "US");
    private static final Set<String> CONSUMERS = Set.of("Codex", "Claude", "Unknown");
    private static final Set<String> KINDS = Set.of("DAILY", "LEGACY_APPENDIX");
    private static final Set<String> STATUSES = Set.of("VERIFIED", "INCOMPLETE", "IMPORTED");

    private final InvestmentReportStore store;
    private final CurrentUserContext currentUser;

    public InvestmentReportService(InvestmentReportStore store, CurrentUserContext currentUser) {
        this.store = store;
        this.currentUser = currentUser;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public InvestmentReport.Receipt archive(InvestmentReport.Content report) {
        validate(report);
        String expectedHash = contentHash(report.html(), report.text());
        store.insertIfAbsent(report, expectedHash);
        // A competing insert can win. A separate read gets its committed row at READ COMMITTED.
        InvestmentReport.Entry stored = store.findByRunKey(report.runKey()).orElseThrow();
        if (!stored.content().equals(report) || !stored.summary().contentSha256().equals(expectedHash)) {
            throw new Problem(Failure.CONFLICT);
        }
        return new InvestmentReport.Receipt(stored.summary().id(), stored.summary().runKey(),
                stored.summary().contentSha256());
    }

    @Transactional(readOnly = true)
    public List<InvestmentReport.Summary> list(LocalDate date) {
        requireActiveAdmin();
        validateDate(date);
        return store.listByDate(date);
    }

    @Transactional(readOnly = true)
    public InvestmentReport.Entry detail(long id) {
        requireActiveAdmin();
        return store.findById(id).orElseThrow(() -> new Problem(Failure.NOT_FOUND));
    }

    private void requireActiveAdmin() {
        if (!currentUser.hasUser()) {
            throw new Problem(Failure.UNAUTHENTICATED);
        }
        if (!currentUser.isAdmin() || !"ACTIVE".equals(currentUser.getStatus())) {
            throw new Problem(Failure.FORBIDDEN);
        }
    }

    private static void validate(InvestmentReport.Content report) {
        validateDate(report.reportDate());
        if (report.runKey() == null || !RUN_KEY.matcher(report.runKey()).matches()
                || !validCode(SESSIONS, report.session()) || !validCode(CONSUMERS, report.consumer())
                || !validCode(KINDS, report.kind()) || !validCode(STATUSES, report.status())
                || !validText(report.title()) || report.title().isBlank()
                || report.title().codePointCount(0, report.title().length()) > 512
                || !validText(report.html()) || !validText(report.text()) || report.text().isBlank()) {
            throw new Problem(Failure.INVALID);
        }

        boolean historical = HISTORY_KEY.matcher(report.runKey()).matches();
        boolean appendix = "LEGACY_APPENDIX".equals(report.kind());
        if ((report.runKey().startsWith("legacy:") && !historical)
                || (appendix && (!historical || "US".equals(report.session())))
                || (historical && appendix != report.runKey().endsWith(".appendix"))
                || (!historical && report.html().isBlank())) {
            throw new Problem(Failure.INVALID);
        }
    }

    private static void validateDate(LocalDate date) {
        if (date == null || date.getYear() < 1 || date.getYear() > 9999) {
            throw new Problem(Failure.INVALID);
        }
    }

    private static boolean validCode(Set<String> valid, String value) {
        return value != null && valid.contains(value);
    }

    private static boolean validText(String value) {
        return value != null && value.indexOf(0) < 0 && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }

    private static String contentHash(String html, String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(html.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    public enum Failure {INVALID, CONFLICT, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND}

    public static final class Problem extends RuntimeException {
        private final Failure failure;

        public Problem(Failure failure) {
            super(failure.name());
            this.failure = failure;
        }

        public Failure failure() {
            return failure;
        }
    }
}
