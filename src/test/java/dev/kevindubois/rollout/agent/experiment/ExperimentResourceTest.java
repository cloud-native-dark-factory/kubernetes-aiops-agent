package dev.kevindubois.rollout.agent.experiment;

import dev.kevindubois.rollout.agent.observability.ActivityEvents;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.concurrent.TimeoutException;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@QuarkusTest
class ExperimentResourceTest {

    @InjectMock
    ExperimentService experimentService;

    @InjectMock
    ActivityEvents activityEvents;

    @Test
    void postEvaluateReturns200WithMappedJsonContract() throws Exception {
        ExperimentResponse expected = new ExperimentResponse(
                "promote_candidate",
                true,
                "single-step",
                0.42,
                0.54,
                0.12,
                5.38,
                1000L,
                1000L,
                0.05,
                200,
                true,
                "Candidate 'single-step' achieved statistically significant lift of +12.0pp",
                null);
        when(experimentService.evaluate(any(ExperimentRequest.class))).thenReturn(expected);

        given()
                .contentType("application/json")
                .body(Map.of(
                        "namespace", "quarkus-demo",
                        "baselineSelector", "variant=baseline",
                        "candidateSelector", "variant=single-step",
                        "finalMeasurement", false))
                .when()
                .post("/experiment/evaluate")
                .then()
                .statusCode(200)
                .body("decision", equalTo("promote_candidate"))
                .body("promoteCandidate", equalTo(true))
                .body("winner", equalTo("single-step"))
                .body("baselineRate", equalTo(0.42f))
                .body("candidateRate", equalTo(0.54f))
                .body("lift", equalTo(0.12f))
                .body("zScore", equalTo(5.38f))
                .body("baselineSamples", equalTo(1000))
                .body("candidateSamples", equalTo(1000))
                .body("minLift", equalTo(0.05f))
                .body("minSamples", equalTo(200))
                .body("healthGuardrailPassed", equalTo(true))
                .body("reason", equalTo("Candidate 'single-step' achieved statistically significant lift of +12.0pp"))
                .body("error", nullValue());

        ArgumentCaptor<ExperimentRequest> captor = ArgumentCaptor.forClass(ExperimentRequest.class);
        verify(experimentService).evaluate(captor.capture());
        assertThat(captor.getValue().namespace()).isEqualTo("quarkus-demo");
        assertThat(captor.getValue().baselineSelector()).isEqualTo("variant=baseline");
        assertThat(captor.getValue().candidateSelector()).isEqualTo("variant=single-step");
        assertThat(captor.getValue().isFinalMeasurement()).isFalse();
    }

    @Test
    void missingNamespaceReturns400WithoutCallingService() throws Exception {
        given()
                .contentType("application/json")
                .body(Map.of("finalMeasurement", true))
                .when()
                .post("/experiment/evaluate")
                .then()
                .statusCode(400)
                .body("promoteCandidate", equalTo(false))
                .body("error", equalTo("namespace is required"));

        verify(experimentService, never()).evaluate(any());
    }

    @Test
    void invalidSpecYamlMapsIllegalArgumentTo400() throws Exception {
        when(experimentService.evaluate(any(ExperimentRequest.class)))
                .thenThrow(new IllegalArgumentException("Invalid dark-factory spec YAML"));

        given()
                .contentType("application/json")
                .body(Map.of(
                        "namespace", "quarkus-demo",
                        "specYaml", "experiment: [broken"))
                .when()
                .post("/experiment/evaluate")
                .then()
                .statusCode(400)
                .body("promoteCandidate", equalTo(false))
                .body("error", equalTo("Invalid dark-factory spec YAML"));
    }

    @Test
    void timeoutMapsTo504() throws Exception {
        when(experimentService.evaluate(any(ExperimentRequest.class)))
                .thenThrow(new TimeoutException("upstream timeout"));

        given()
                .contentType("application/json")
                .body(Map.of("namespace", "quarkus-demo"))
                .when()
                .post("/experiment/evaluate")
                .then()
                .statusCode(504)
                .body("promoteCandidate", equalTo(false))
                .body("error", equalTo("Experiment evaluation timed out"));
    }

    @Test
    void unexpectedFailureMapsTo500() throws Exception {
        when(experimentService.evaluate(any(ExperimentRequest.class)))
                .thenThrow(new RuntimeException("Prometheus unreachable"));

        given()
                .contentType("application/json")
                .body(Map.of("namespace", "quarkus-demo"))
                .when()
                .post("/experiment/evaluate")
                .then()
                .statusCode(500)
                .body("promoteCandidate", equalTo(false))
                .body("error", equalTo("Error: Prometheus unreachable"));
    }
}
