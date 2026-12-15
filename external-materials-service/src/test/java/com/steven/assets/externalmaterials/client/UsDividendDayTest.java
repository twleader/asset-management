package com.steven.assets.externalmaterials.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.externalmaterials.model.marketdata.DividendData.FetchStatus;
import com.steven.assets.externalmaterials.model.marketdata.DividendNormalization;
import com.steven.assets.externalmaterials.service.port.UsDividendDaySource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class UsDividendDayTest {
    private static final LocalDate DATE = LocalDate.parse("2026-12-15");
    private static final Instant NOW = Instant.parse("2026-12-15T09:03:00Z");
    private static final URI URL = URI.create("https://api.nasdaq.com/api/calendar/dividends?date=" + DATE);
    private static final String CASH = """
            {"symbol":"ABC.A","dividend_Ex_Date":"12/15/2026","dividend_Type":"Cash",
             "dividend_Rate":"0.123456789012345678","payment_Date":"1/12/2027"}""";
    private final HttpClient http = mock(HttpClient.class);
    private final NasdaqDividendCalendarClient client = new NasdaqDividendCalendarClient(
            http, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));

    private String calendar(String rows) {
        return """
                {"data":{"calendar":{"asOf":"Tue, Dec 15, 2026","rows":%s}},"status":{"rCode":200}}
                """.formatted(rows);
    }

    @SuppressWarnings("unchecked")
    private UsDividendDaySource.Day read(String body, int status, URI endpoint) throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.uri()).thenReturn(endpoint);
        when(response.body()).thenReturn(body);
        when(http.send(any(), any())).thenAnswer(call -> response);
        return client.fetchSessionDay(DATE);
    }

    @Test
    void explicitlyEmptyAndValidSingleDayProduceOnlySameDayEvidence() throws Exception {
        for (String rows : List.of("null", "[]")) {
            var x = read(calendar(rows), 200, URL).forSymbol("ABC");
            assertThat(x.status()).isEqualTo(FetchStatus.EMPTY_COMPLETE);
            assertThat(x.events()).isEmpty();
            assertThat(x.scopeFrom()).isEqualTo(DATE);
            assertThat(x.scopeTo()).isEqualTo(DATE);
            assertThat(x.capturedAt()).isEqualTo(NOW);
            assertThat(x.sourceAvailableAt()).isEqualTo(NOW);
            assertThat(x.sourceUrls()).containsExactly(URL.toString());
            assertThat(x.normalizerVersion()).isEqualTo(2);
            assertThat(x.amountBasis()).isEqualTo("NOMINAL_PER_EX_DATE");
            assertThat(x.source()).isEqualTo("NASDAQ_DIVIDEND_CALENDAR");
            assertThat(x.dateGroupsComplete()).isTrue();
        }
        verify(http, times(2)).send(argThat((HttpRequest r) -> r.uri().equals(URL)
                && r.timeout().isPresent() && r.method().equals("GET")), any());
    }

    @Test
    void dayIsolationDoesNotWeakenTheExistingFortyFiveDayParser() throws Exception {
        var body = calendar("[" + CASH + "," + CASH.replace("Cash", "Stock").replace("ABC.A", "OTHER")
                + "," + CASH.replace("ABC.A", "UNPAID").replace("1/12/2027", "--")
                + "," + CASH.replace("ABC.A", "INVALID").replace("0.123456789012345678", "N/A") + "]");
        var day = read(body, 200, URL);
        for (String code : List.of("OTHER", "UNPAID", "INVALID")) {
            assertThat(day.forSymbol(code).status()).isEqualTo(FetchStatus.FAILED);
            assertThat(day.forSymbol(code).dateGroupsComplete()).isFalse();
            assertThat(day.forSymbol(code).errorReason()).isNotBlank();
        }
        assertThat(day.forSymbol("ABC").status()).isEqualTo(FetchStatus.EMPTY_COMPLETE);
        assertThat(day.forSymbol("ABC.A").status()).isEqualTo(FetchStatus.COMPLETE);
        assertThat(day.forSymbol("abc.a").events()).singleElement().satisfies(event -> {
            assertThat(event.cashDividend()).isEqualByComparingTo("0.123456789012345678");
            assertThat(event.upstreamComponentId()).isEqualTo(DividendNormalization.componentId(
                    "NASDAQ_CALENDAR", "ABC.A", "2026-12-15", "Cash", "2027-01-12"));
        });
        verify(http).send(any(), any());
        assertThat(client.parseDay(DATE, body).complete()).isFalse();
    }

    @Test
    void conflictingComponentOrUncertainSameSymbolCannotBecomeAnEmptyDay() throws Exception {
        for (String invalid : List.of(CASH.replace("0.123456789012345678", "3.50"),
                CASH.replace("Cash", "Unknown"), CASH.replace("0.123456789012345678", "0"),
                CASH.replace("1/12/2027", "02/29/2027"))) {
            var result = read(calendar("[" + CASH + "," + invalid + "]"), 200, URL).forSymbol("ABC.A");
            assertThat(result.status()).isEqualTo(FetchStatus.FAILED);
            assertThat(result.events()).isEmpty();
        }
        var x = read(calendar("[" + CASH + "," + CASH.replace("Cash", "Special Cash") + "]"), 200, URL);
        assertThat(x.forSymbol("ABC.A").events()).hasSize(2);
    }

    @Test
    void identityTruncationAndMalformedEnvelopeRejectTheWholeDay() throws Exception {
        String body = calendar("[" + CASH + "]");
        for (String invalid : List.of(body.replace("200", "204"), body.replace("15, 2026", "16, 2026"),
                body.replace("12/15/2026", "12/14/2026"), body.replace("ABC.A", "N/A"),
                body.replace("ABC.A", ""), body.replace("ABC.A", "A B"), body.replace("symbol", "code"),
                body.replace("rows", "data"), calendar("{}"), calendar("null") + "{}",
                body.replace("\"rows\":", "\"rows\":null,\"rows\":"),
                body.replace("\"rows\":", "\"totalRecords\":2,\"rows\":"),
                body.replace("\"calendar\":", "\"hasMore\":true,\"calendar\":"),
                body.replace("\"rows\":", "\"offset\":1,\"rows\":"))) {
            var result = read(invalid, 200, URL).forSymbol("OTHER");
            assertThat(result.status()).as(invalid).isEqualTo(FetchStatus.FAILED);
            assertThat(result.dateGroupsComplete()).isFalse();
        }
        assertThat(read(body, 503, URL).forSymbol("OTHER").complete()).isFalse();
        assertThat(read(body, 200, URI.create("https://example.com")).forSymbol("OTHER").complete()).isFalse();
        assertThat(client.fetchSessionDay(DATE.minusDays(1)).forSymbol("OTHER").complete()).isFalse();
    }
}
