package com.steven.assets.externalmaterials.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.externalmaterials.model.marketdata.DividendData.DividendEvent;
import com.steven.assets.externalmaterials.model.marketdata.DividendNormalization;
import com.steven.assets.externalmaterials.service.port.EtfDistributionSource;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 證交所「ETF 分配收益」整批公告，不逐檔查詢。 */
@Component
@Slf4j
public class TwseEtfDistributionClient implements EtfDistributionSource {

    static final String TWSE_URL = "https://www.twse.com.tw/rwd/zh/ETF/etfDiv";
    static final int BODY_LIMIT = 8 * 1024 * 1024;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final List<String> FIELD_PREFIXES = List.of(
            "證券代號", "證券簡稱", "除息交易日", "收益分配基準日", "收益分配發放日", "收益分配金額");
    private static final Pattern ROC_DATE = Pattern.compile("(\\d{2,3})年(\\d{1,2})月(\\d{1,2})日");

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final String baseUrl;

    public TwseEtfDistributionClient() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build(), new ObjectMapper(), TWSE_URL);
    }

    TwseEtfDistributionClient(HttpClient http, ObjectMapper mapper, String baseUrl) {
        this.http = http;
        this.mapper = mapper;
        this.baseUrl = baseUrl;
    }

    @Override
    public Distributions fetch(LocalDate from, LocalDate to) {
        String url = baseUrl + "?startDate=" + from.format(DateTimeFormatter.BASIC_ISO_DATE)
                + "&endDate=" + to.format(DateTimeFormatter.BASIC_ISO_DATE) + "&response=json";
        try {
            return new Distributions(url, parse(download(url), from, to));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("證交所 ETF 分配收益讀取中斷", e);
        } catch (ExecutionException | TimeoutException | java.io.IOException e) {
            Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException("證交所 ETF 分配收益讀取失敗: " + cause, e);
        }
    }

    private byte[] download(String url) throws InterruptedException, ExecutionException, TimeoutException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(REQUEST_TIMEOUT)
                .header("User-Agent", "Mozilla/5.0").header("Accept", "application/json").GET().build();
        // 上限在接收過程中生效；整體逾時另涵蓋回應本文，避免傳輸停滯時卡住排程。
        CompletableFuture<HttpResponse<byte[]>> pending = http.sendAsync(request,
                HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), BODY_LIMIT));
        try {
            HttpResponse<byte[]> response = pending.get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            require(response.statusCode() == 200, "HTTP " + response.statusCode());
            return response.body();
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }

    private Map<String, List<DividendEvent>> parse(byte[] body, LocalDate from, LocalDate to)
            throws java.io.IOException {
        JsonNode root = mapper.readTree(body);
        require(root != null && "ok".equals(root.path("status").asText()), "status 不是 ok");
        JsonNode fields = root.path("fields");
        require(fields.isArray() && fields.size() >= FIELD_PREFIXES.size(), "fields 不符");
        for (int i = 0; i < FIELD_PREFIXES.size(); i++) {
            require(fields.get(i).asText().startsWith(FIELD_PREFIXES.get(i)), "fields 第 " + (i + 1) + " 欄不符");
        }
        require(root.path("data").isArray(), "data 不是陣列");

        Set<String> rejected = new HashSet<>();
        Map<String, List<Row>> rowsByCode = new LinkedHashMap<>();
        for (JsonNode node : root.path("data")) {
            String code = text(node.path(0));
            if (code.isEmpty()) {
                log.warn("證交所 ETF 分配收益有一列缺少證券代號，已略過");
                continue;
            }
            try {
                Row row = row(node);
                List<Row> rows = rowsByCode.computeIfAbsent(code, ignored -> new ArrayList<>());
                if (!row.exDate().isBefore(from) && !row.exDate().isAfter(to)) rows.add(row);
            } catch (RuntimeException e) {
                if (rejected.add(code)) log.warn("證交所 ETF 分配收益 {} 資料不合格，捨棄該代號: {}", code, e.getMessage());
            }
        }

        Map<String, List<DividendEvent>> result = new LinkedHashMap<>();
        rowsByCode.forEach((code, rows) -> {
            if (!rejected.contains(code) && !rows.isEmpty()) result.put(code, events(code, rows));
        });
        return result;
    }

    private static Row row(JsonNode node) {
        require(node.size() >= FIELD_PREFIXES.size(), "欄位數不足");
        LocalDate exDate = rocDate(text(node.get(2)));
        String payment = text(node.get(4));
        LocalDate paymentDate = payment.isEmpty() ? null : rocDate(payment);
        require(paymentDate == null || !paymentDate.isBefore(exDate), "發放日早於除息日");
        String amountText = text(node.get(5)).replace(",", "");
        BigDecimal amount = amountText.isEmpty() ? null : DividendNormalization.exact(new BigDecimal(amountText));
        require(amount == null || amount.signum() > 0, "金額不是正數");
        return new Row(exDate, paymentDate, amount);
    }

    /** 發放日空白的列略過；同日多列內容相同就合併，否則只捨棄該日期。 */
    private static List<DividendEvent> events(String code, List<Row> rows) {
        Map<LocalDate, Row> byDate = new TreeMap<>();
        Set<LocalDate> conflicts = new HashSet<>();
        for (Row row : rows) {
            if (row.paymentDate() == null) continue;
            Row prior = byDate.putIfAbsent(row.exDate(), row);
            if (prior != null && !prior.sameFacts(row) && conflicts.add(row.exDate())) {
                log.warn("證交所 ETF 分配收益 {} 於 {} 有多列內容不一致，捨棄該日期", code, row.exDate());
            }
        }
        byDate.keySet().removeAll(conflicts);
        return byDate.values().stream().map(row -> new DividendEvent(row.exDate().getYear(), row.amount(), null,
                row.exDate().toString(), null, row.paymentDate().toString(), null,
                DividendNormalization.componentId(PROVIDER, code, row.exDate().toString()))).toList();
    }

    private static LocalDate rocDate(String value) {
        Matcher matcher = ROC_DATE.matcher(value);
        require(matcher.matches(), "日期不可解析: " + value);
        return LocalDate.of(Integer.parseInt(matcher.group(1)) + 1911,
                Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)));
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? "" : node.asText().trim();
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }

    private record Row(LocalDate exDate, LocalDate paymentDate, BigDecimal amount) {
        boolean sameFacts(Row other) {
            return paymentDate.equals(other.paymentDate()) && (amount == null ? other.amount() == null
                    : other.amount() != null && amount.compareTo(other.amount()) == 0);
        }
    }
}
