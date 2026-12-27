package dev.nightshift.app.api;

import static dev.nightshift.app.Scenario.DAY_1;
import static dev.nightshift.app.Scenario.DAY_2;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The API of the whole application, with jobs that are really run. */
@IntegrationTest
class ApiIT {

    private static final String START = "/api/v1/jobs/endOfDayCloseJob/executions";

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private Scenario scenario;

    @BeforeEach
    void bothDaysAreDelivered() throws Exception {
        scenario.reset().deliver(DAY_1).deliver(DAY_2);
    }

    private MvcTestResult post(String uri, String json) {
        return mvc.post()
                .uri(uri)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json)
                .exchange();
    }

    private MvcTestResult get(String uri) {
        return mvc.get().uri(uri).exchange();
    }

    /** Starts the end-of-day job through the API and waits for its end by asking the API. */
    private String runDay(String date) throws Exception {
        MvcTestResult started = post(START, "{\"businessDate\":\"" + date + "\"}");
        assertThat(started).hasStatus(HttpStatus.ACCEPTED);
        String location = started.getResponse().getHeader("Location");
        Instant deadline = Instant.now().plusSeconds(60);
        while (get(location).getResponse().getContentAsString().contains("\"endedAt\":null")) {
            assertThat(Instant.now()).isBefore(deadline);
            Thread.sleep(50);
        }
        return location;
    }

    @Test
    void listsAllJobsWithDescriptions() {
        assertThat(get("/api/v1/jobs")).hasStatusOk().bodyJson().satisfies(json -> {
            assertThat(json).extractingPath("$[*].name").asArray().contains("salesImportJob", "endOfDayCloseJob");
            assertThat(json)
                    .extractingPath("$[?(@.description == '')]")
                    .asArray()
                    .isEmpty();
        });
    }

    @Test
    void runsADayAndShowsItsResults() throws Exception {
        assertThat(get("/api/v1/business-days/2026-12-17")).hasStatus(HttpStatus.NOT_FOUND);
        runDay("2026-12-16");
        String location = runDay("2026-12-17");

        assertThat(get(location)).hasStatusOk().bodyJson().satisfies(json -> {
            assertThat(json).extractingPath("$.job").isEqualTo("endOfDayCloseJob");
            assertThat(json).extractingPath("$.status").isEqualTo("COMPLETED");
            assertThat(json).extractingPath("$.result").isEqualTo("COMPLETED_WITH_DISCREPANCIES");
            assertThat(json).extractingPath("$.startedBy").isEqualTo("api");
            assertThat(json).extractingPath("$.steps[0].name").isEqualTo("endOfDayCloseJob.openDay");
        });
        assertThat(get("/api/v1/executions?businessDate=2026-12-17&limit=3"))
                .bodyJson()
                .extractingPath("$.length()")
                .isEqualTo(3);
        assertThat(get("/api/v1/business-days")).bodyJson().satisfies(json -> {
            assertThat(json).extractingPath("$[0].businessDate").isEqualTo("2026-12-17");
            assertThat(json).extractingPath("$[1].status").isEqualTo("CLOSED");
        });
        assertThat(get("/api/v1/business-days/2026-12-17")).bodyJson().satisfies(json -> {
            assertThat(json).extractingPath("$.status").isEqualTo("CLOSED_WITH_EXCEPTIONS");
            assertThat(json).extractingPath("$.stores.length()").isEqualTo(6);
            assertThat(json).extractingPath("$.stores[3].note").isEqualTo("TENDER_0004_20261217.json is missing");
            assertThat(json).extractingPath("$.stores[2].shrinkageValue").isEqualTo(266.20);
        });
        assertThat(get("/api/v1/business-days/2026-12-17/discrepancies?size=5&page=2"))
                .bodyJson()
                .satisfies(json -> {
                    assertThat(json).extractingPath("$.total").isEqualTo(13);
                    assertThat(json).extractingPath("$.items.length()").isEqualTo(3);
                });
        assertThat(get("/api/v1/business-days/2026-12-17/rejects")).bodyJson().satisfies(json -> {
            assertThat(json).extractingPath("$.total").isEqualTo(12);
            assertThat(json).extractingPath("$.items[0].reason").isEqualTo("INVALID_UNIT_PRICE");
        });

        assertThat(post(START, "{\"businessDate\":\"2026-12-17\"}"))
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson()
                .extractingPath("$.detail")
                .asString()
                .contains("request a rerun");
        assertThat(mvc.post().uri(location + "/restart")).hasStatus(HttpStatus.CONFLICT);
        assertThat(mvc.post().uri(location + "/stop")).hasStatus(HttpStatus.CONFLICT);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{}                                              | 400 | businessDate must not be null",
                "{\"businessDate\":\"17.12.2026\"}               | 400 | Failed to read request",
                "{\"businessDate\":\"2026-12-17\",\"reRun\":true} | 400 | Failed to read request",
                "{\"businessDate\":\"2999-01-01\"}               | 409 | 2999-01-01 is in the future",
            })
    void explainsWhatIsWrongWithARequestInEnglish(String body, int status, String detail) {
        assertThat(post(START, body))
                .hasStatus(status)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson()
                .extractingPath("$.detail")
                .isEqualTo(detail);
        assertThat(scenario.query("SELECT count(*) FROM batch.batch_job_execution"))
                .containsExactly("0");
    }

    @ParameterizedTest
    @CsvSource({
        "/api/v1/executions/999, 404",
        "/api/v1/executions/abc, 400",
        "/api/v1/executions?limit=0, 400",
        "/api/v1/business-days/2026-12-17/rejects, 404",
        "/api/v1/business-days/2026-12-17/discrepancies?size=501, 400",
        "/api/v1/business-days/yesterday, 400",
        "/api/v1/nothing, 404",
    })
    void answersMistakesWithAProblemDetail(String uri, int status) {
        assertThat(get(uri)).hasStatus(status).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
    }

    /** Browsers do not send the other header to addresses in a network that are reached without HTTPS. */
    @ParameterizedTest
    @CsvSource({
        "http://evil.example, 403",
        "http://nightshift:9999, 403",
        "null, 403",
        "http://nightshift:8080, 404",
        "https://NIGHTSHIFT:8080, 404",
    })
    void otherWebsitesCannotControlJobsOverPlainHttp(String origin, int status) {
        assertThat(mvc.post()
                        .uri("/api/v1/executions/999/stop")
                        .header("Host", "nightshift:8080")
                        .header("Origin", origin))
                .hasStatus(status)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
    }

    @ParameterizedTest
    @CsvSource({"cross-site, 403", "same-site, 403", "same-origin, 404", "none, 404"})
    void otherWebsitesCannotControlJobs(String origin, int status) {
        assertThat(mvc.post().uri("/api/v1/executions/999/stop").header("Sec-Fetch-Site", origin))
                .hasStatus(status)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(mvc.get().uri("/api/v1/jobs").header("Sec-Fetch-Site", origin))
                .hasStatusOk();
    }

    @Test
    void documentsItself() {
        assertThat(get("/v3/api-docs")).hasStatusOk().bodyJson().satisfies(json -> {
            assertThat(json).extractingPath("$.info.title").isEqualTo("Nightshift");
            assertThat(json).extractingPath("$.paths.length()").isEqualTo(10);
        });
        assertThat(get("/swagger-ui.html")).hasStatus3xxRedirection();
    }
}
