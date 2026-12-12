package com.steven.assets.bff.investmentreport;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

record InvestmentReportListing(List<Session> sessions, List<Appendix> appendices) {
    private static final List<String> SESSION_ORDER = List.of("TW_MORNING", "TW_NOON", "US");
    private static final Pattern LEGACY_APPENDIX = Pattern.compile("(legacy:[a-f0-9]{64})\\.appendix");

    static InvestmentReportListing from(List<Summary> reports) {
        Map<String, List<Summary>> sessions = new LinkedHashMap<>();
        SESSION_ORDER.forEach(code -> sessions.put(code, new ArrayList<>()));
        Map<String, Summary> dailyByRunKey = new HashMap<>();
        List<Summary> appendices = new ArrayList<>();
        for (Summary report : reports) {
            switch (report.kind()) {
                case "DAILY" -> {
                    var session = sessions.get(report.session());
                    if (session == null) {
                        throw new IllegalArgumentException("Invalid report session");
                    }
                    session.add(report);
                    dailyByRunKey.put(report.runKey(), report);
                }
                case "LEGACY_APPENDIX" -> appendices.add(report);
                default -> throw new IllegalArgumentException("Invalid report kind");
            }
        }
        var sessionList = sessions.entrySet().stream()
                .map(entry -> new Session(entry.getKey(), List.copyOf(entry.getValue()))).toList();
        var appendixList = appendices.stream().map(report -> {
            var key = LEGACY_APPENDIX.matcher(report.runKey());
            var original = key.matches() ? dailyByRunKey.get(key.group(1) + ".daily") : null;
            return new Appendix(report, original);
        }).toList();
        return new InvestmentReportListing(sessionList, appendixList);
    }

    record Session(String code, List<Summary> reports) {}
    record Appendix(Summary report, @JsonInclude(JsonInclude.Include.ALWAYS) Summary original) {}
    record Summary(long id, String runKey, String reportDate, String session, String consumer,
                   String kind, String status, String title, String createdAt, String contentSha256) {}
}
