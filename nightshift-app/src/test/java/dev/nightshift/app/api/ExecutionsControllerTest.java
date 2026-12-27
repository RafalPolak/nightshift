package dev.nightshift.app.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.nightshift.app.ops.ExecutionQueries;
import dev.nightshift.app.ops.ExecutionQueries.Execution;
import dev.nightshift.app.ops.JobRunner;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The answers that are hard to provoke with real jobs. {@link ApiIT} covers everything else. */
class ExecutionsControllerTest {

    private final JobRunner runner = mock();
    private final ExecutionQueries executions = mock();
    private final MockMvcTester mvc = MockMvcTester.of(
            List.of(new ExecutionsController(runner, executions)),
            builder -> builder.setControllerAdvice(new ApiErrors()).build());

    @BeforeEach
    void execution8ContinuesExecution7() {
        JobExecution continued = mock();
        when(continued.getId()).thenReturn(8L);
        when(runner.relaunch(7, "api")).thenReturn(continued);
        when(executions.get(8)).thenReturn(execution(8, "STARTED"));
        when(executions.get(7)).thenReturn(execution(7, "STOPPING"));
    }

    private static Execution execution(long id, String status) {
        return new Execution(
                id, "salesImportJob", LocalDate.of(2026, 12, 17), null, status, "UNKNOWN", "api", null, null);
    }

    @Test
    void aRestartAnswersWithTheNewExecution() {
        assertThat(mvc.post().uri("/api/v1/executions/7/restart"))
                .hasStatus(HttpStatus.ACCEPTED)
                .hasHeader("Location", "/api/v1/executions/8")
                .bodyJson()
                .extractingPath("$.id")
                .isEqualTo(8);
    }

    @Test
    void aStopAnswersAtOnceAlthoughTheJobIsStillRunning() {
        assertThat(mvc.post().uri("/api/v1/executions/7/stop"))
                .hasStatus(HttpStatus.ACCEPTED)
                .hasHeader("Location", "/api/v1/executions/7")
                .bodyJson()
                .extractingPath("$.status")
                .isEqualTo("STOPPING");
        verify(runner).requestStop(7);
    }

    /** The message of such an error can contain SQL or addresses, which are nobody's business. */
    @Test
    void anUnexpectedErrorIsAProblemDetailWithoutInternalDetails() {
        when(executions.get(9)).thenThrow(new DataAccessResourceFailureException("jdbc:postgresql://db:5432 refused"));

        assertThat(mvc.get().uri("/api/v1/executions/9"))
                .hasStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyText()
                .contains("The log of the application says what")
                .doesNotContain("jdbc", "refused");
    }
}
