package com.steven.assets.bff.commodityprice;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommodityPriceSummaryTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 3, 31);

    private static Map<String, Object> row(String date, Object close) {
        return Map.of("priceDate", date, "closePrice", close);
    }

    @Test
    void latestUsesTheLastTwoRowsAndSkipsEmptySeries() {
        var summary = CommodityPriceSummary.of(Map.of(
                "WTI", List.of(row("2026-03-29", 50), row("2026-03-30", "80.0000"), row("2026-03-31", 82.5)),
                "BRENT", List.of(row("2026-03-31", 70)),
                "GOLD", List.of()), TODAY);

        assertThat(summary.latest()).containsOnlyKeys("WTI", "BRENT");
        var wti = summary.latest().get("WTI");
        assertThat(wti.date()).isEqualTo(TODAY);
        assertThat(wti.close()).isEqualByComparingTo("82.5");
        assertThat(wti.change()).isEqualByComparingTo("2.5");
        assertThat(wti.changePct()).isEqualByComparingTo("3.125");
        assertThat(summary.latest().get("BRENT").change()).isZero();
        assertThat(summary.latest().get("BRENT").changePct()).isZero();
    }

    @Test
    void responseIsImmutableAtEveryLevelAndInvalidDatesAreSkipped() {
        var summary = CommodityPriceSummary.of(Map.of(
                "WTI", List.of(row("2026-03-31", 5), row("not-a-date", 9))), TODAY);
        assertThat(summary.latest().get("WTI").close()).isEqualByComparingTo("5");
        assertThatThrownBy(() -> summary.latest().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> summary.ranges().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> summary.ranges().get("all").clear()).isInstanceOf(UnsupportedOperationException.class);

        var latest = new HashMap<>(summary.latest());
        var copy = new CommodityPriceSummary(latest, Map.of());
        latest.clear();
        assertThat(copy.latest()).containsOnlyKeys("WTI");
    }

    @Test
    void zeroPreviousCloseYieldsZeroPercentButKeepsTheChange() {
        var latest = CommodityPriceSummary.of(
                Map.of("WTI", List.of(row("2026-03-30", 0), row("2026-03-31", 5))), TODAY).latest().get("WTI");
        assertThat(latest.change()).isEqualByComparingTo("5");
        assertThat(latest.changePct()).isZero();
    }

    /** 3/31 減一個月為 2/28（月底截短，與前端 dayjs 相同），切點當日要算入。 */
    @Test
    void rangesIncludeTheCutoffDayAndOmitEmptyOnes() {
        var ranges = CommodityPriceSummary.of(Map.of(
                "WTI", List.of(row("2020-01-02", 10), row("2026-02-27", 999), row("2026-02-28", 100),
                        row("2026-03-10", 80), row("2026-03-31", 90)),
                "GOLD", List.of(row("2025-12-30", 2000))), TODAY).ranges();

        assertThat(ranges.get("1m")).containsOnlyKeys("WTI");
        var month = ranges.get("1m").get("WTI");
        assertThat(month.latest()).isEqualByComparingTo("90");
        assertThat(month.max()).isEqualByComparingTo("100");
        assertThat(month.min()).isEqualByComparingTo("80");
        assertThat(month.avg()).isEqualByComparingTo("90");
        assertThat(month.changePct()).isEqualByComparingTo("-10");
        assertThat(ranges.get("3m")).containsOnlyKeys("WTI");
        assertThat(ranges.get("6m")).containsOnlyKeys("WTI", "GOLD");
        assertThat(ranges.get("5y").get("WTI").max()).isEqualByComparingTo("999");
        assertThat(ranges.get("5y").get("WTI").min()).isEqualByComparingTo("80");
        assertThat(ranges.get("all").get("WTI").min()).isEqualByComparingTo("10");
    }

    @Test
    void rangeKeysAndMonthsMatchTheView() throws Exception {
        String view = Files.readString(Path.of("../frontend/src/views/CommodityPriceView.vue"));
        String options = view.substring(view.indexOf("const rangeOptions = ["));
        options = options.substring(0, options.indexOf("\n]"));
        var matcher = Pattern.compile("key: '(\\w+)', label: '\\w+', months: (\\w+)").matcher(options);
        List<String> keys = new ArrayList<>();
        while (matcher.find()) {
            String key = matcher.group(1);
            keys.add(key);
            LocalDate cutoff = matcher.group(2).equals("null") ? LocalDate.of(1990, 1, 1)
                    : TODAY.minusMonths(Long.parseLong(matcher.group(2)));
            var onCutoff = Map.of("WTI", List.of(row(cutoff.toString(), 1)));
            assertThat(CommodityPriceSummary.of(onCutoff, TODAY).ranges().get(key)).as(key).containsKey("WTI");
            if (matcher.group(2).equals("null")) continue;
            var before = Map.of("WTI", List.of(row(cutoff.minusDays(1).toString(), 1)));
            assertThat(CommodityPriceSummary.of(before, TODAY).ranges().get(key)).as(key).isEmpty();
        }
        assertThat(CommodityPriceSummary.of(Map.of(), TODAY).ranges().keySet()).containsExactlyElementsOf(keys);
    }

    @Test
    void endpointKeepsSeriesAndAddsSummary() throws Exception {
        String series = "{\"WTI\":[{\"priceDate\":\"2020-01-02\",\"closePrice\":61.1800}],\"GOLD\":[]}";
        var controller = new CommodityPriceBffController(WebClient.builder()
                .exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header("Content-Type", "application/json")
                        .body(request.method().name().equals("POST") ? "" : series).build())).build());

        var json = new ObjectMapper().findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).valueToTree(controller.getHistory().block().getBody());

        assertThat(json.get("series")).isEqualTo(new ObjectMapper().readTree(series));
        assertThat(json.at("/summary/latest/WTI/close").decimalValue()).isEqualByComparingTo("61.18");
        assertThat(json.at("/summary/latest/WTI/date").asText()).isEqualTo("2020-01-02");
        assertThat(json.at("/summary/latest").has("GOLD")).isFalse();
        assertThat(json.at("/summary/ranges/all/WTI").properties()).extracting(Map.Entry::getKey)
                .containsExactly("latest", "max", "min", "avg", "changePct");
        assertThat(json.at("/summary/ranges/1m").isEmpty()).isTrue();
    }

    @Test
    void upstreamFailureStillReturnsEmptySeriesAndSummary() {
        var controller = new CommodityPriceBffController(WebClient.builder()
                .exchangeFunction(request -> Mono.error(new IllegalStateException("down"))).build());
        Map<String, Object> body = controller.getHistory().block().getBody();
        assertThat(body.get("series")).isEqualTo(Map.of());
        assertThat(((CommodityPriceSummary) body.get("summary")).latest()).isEmpty();
    }
}
