package dev.kevindubois.rollout.agent.verify;

import dev.kevindubois.rollout.agent.observability.ActivityEvents;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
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
class VerifyResourceTest {

    @InjectMock
    VerifyService verifyService;

    @InjectMock
    ActivityEvents activityEvents;

    @Test
    void postVerifyReturns200WithMappedJsonContract() throws Exception {
        VerifyResponse expected = new VerifyResponse(
                "promote",
                true,
                94,
                "All functional checks and signup conversion SLO passed.",
                "No issues",
                "Promote PR",
                "Preview healthy - promote",
                2,
                0,
                3,
                false,
                null);
        when(verifyService.verify(any(VerifyRequest.class))).thenReturn(expected);

        given()
                .contentType("application/json")
                .body(Map.of(
                        "namespace", "preview-pr-42",
                        "holdoutReport", "all invariants passed",
                        "redactedLiterals", List.of("secret@example.com"),
                        "maxPolls", 3,
                        "pollIntervalSeconds", 5))
                .when()
                .post("/verify")
                .then()
                .statusCode(200)
                .body("action", equalTo("promote"))
                .body("promote", equalTo(true))
                .body("confidence", equalTo(94))
                .body("pollsUsed", equalTo(2))
                .body("attempt", equalTo(0))
                .body("repairBudget", equalTo(3))
                .body("remediationTriggered", equalTo(false))
                .body("sanitizedSummary", equalTo("Preview healthy - promote"))
                .body("error", nullValue());

        ArgumentCaptor<VerifyRequest> captor = ArgumentCaptor.forClass(VerifyRequest.class);
        verify(verifyService).verify(captor.capture());
        assertThat(captor.getValue().namespace()).isEqualTo("preview-pr-42");
        assertThat(captor.getValue().holdoutSummary()).isEqualTo("all invariants passed");
        assertThat(captor.getValue().redactedLiterals()).containsExactly("secret@example.com");
    }

    @Test
    void missingNamespaceReturns400WithoutCallingVerifyService() throws Exception {
        given()
                .contentType("application/json")
                .body(Map.of("maxPolls", 2))
                .when()
                .post("/verify")
                .then()
                .statusCode(400)
                .body("promote", equalTo(false))
                .body("error", equalTo("namespace is required"));

        verify(verifyService, never()).verify(any());
    }

    @Test
    void invalidSpecYamlMapsIllegalArgumentTo400() throws Exception {
        when(verifyService.verify(any(VerifyRequest.class)))
                .thenThrow(new IllegalArgumentException("Invalid dark-factory spec YAML: malformed"));

        given()
                .contentType("application/json")
                .body(Map.of(
                        "namespace", "preview-pr-42",
                        "specYaml", "slos: [broken"))
                .when()
                .post("/verify")
                .then()
                .statusCode(400)
                .body("promote", equalTo(false))
                .body("error", equalTo("Invalid dark-factory spec YAML: malformed"));
    }

    @Test
    void unexpectedFailureMapsTo500() throws Exception {
        when(verifyService.verify(any(VerifyRequest.class)))
                .thenThrow(new RuntimeException("Kubernetes API unreachable"));

        given()
                .contentType("application/json")
                .body(Map.of("namespace", "preview-pr-42"))
                .when()
                .post("/verify")
                .then()
                .statusCode(500)
                .body("promote", equalTo(false))
                .body("confidence", equalTo(0))
                .body("error", equalTo("Error: Kubernetes API unreachable"));
    }

    @Test
    void timeoutMapsTo504() throws Exception {
        when(verifyService.verify(any(VerifyRequest.class)))
                .thenThrow(new TimeoutException("upstream LLM timeout"));

        given()
                .contentType("application/json")
                .body(Map.of("namespace", "preview-pr-42"))
                .when()
                .post("/verify")
                .then()
                .statusCode(504)
                .body("promote", equalTo(false))
                .body("error", equalTo("Verification timed out"));
    }

    @Test
    void errorResponsesSanitizeRedactedHoldoutLiterals() throws Exception {
        when(verifyService.verify(any(VerifyRequest.class)))
                .thenThrow(new RuntimeException("Upstream failed for secret-holdout-email@audit.internal"));

        given()
                .contentType("application/json")
                .body(Map.of(
                        "namespace", "preview-pr-42",
                        "redactedLiterals", List.of("secret-holdout-email@audit.internal")))
                .when()
                .post("/verify")
                .then()
                .statusCode(500)
                .body("error", equalTo("Error: Upstream failed for [REDACTED_HOLDOUT]"));
    }
}
