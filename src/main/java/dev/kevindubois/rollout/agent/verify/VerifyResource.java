package dev.kevindubois.rollout.agent.verify;

import dev.kevindubois.rollout.agent.analysis.FactoryDecisionPolicy;
import dev.kevindubois.rollout.agent.observability.ActivityEvents;
import dev.langchain4j.service.output.OutputParsingException;
import io.quarkus.logging.Log;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import java.util.List;
import java.util.concurrent.TimeoutException;

/**
 * CI-agnostic REST endpoint ({@code POST /verify}) for verifying ephemeral
 * preview deployments against {@code dark-factory-spec.yaml} and optional
 * sealed holdout results. Runs on a virtual thread so bounded
 * {@code gather_more_evidence} poll waits do not tie up REST worker threads.
 */
@Path("/verify")
public class VerifyResource {

    @Inject
    VerifyService verifyService;

    @Inject
    FactoryDecisionPolicy decisionPolicy;

    @Inject
    ActivityEvents activityEvents;

    @POST
    @RunOnVirtualThread
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response verify(VerifyRequest request) {
        int attempt = request != null ? request.attempt() : 0;
        int budget = (request != null && request.repairBudget() != null)
                ? Math.max(0, request.repairBudget())
                : decisionPolicy.defaultRepairBudget();
        List<String> redacted = request != null ? request.redactedLiterals() : List.of();

        if (request == null || request.namespace() == null || request.namespace().isBlank()) {
            return Response.status(Status.BAD_REQUEST)
                    .entity(VerifyResponse.error("namespace is required", "IllegalArgumentException", attempt, budget))
                    .build();
        }

        Log.infof("Received preview verification request for namespace=%s (attempt=%d)",
                request.namespace(), attempt);
        activityEvents.requestStarted("Verify namespace: " + request.namespace());

        try {
            VerifyResponse response = verifyService.verify(request);
            return Response.ok(response).build();

        } catch (IllegalArgumentException e) {
            String safeMessage = HoldoutSanitizer.sanitize(e.getMessage(), redacted);
            Log.warnf("Invalid verification request for namespace=%s: %s", request.namespace(), safeMessage);
            activityEvents.requestFailed("Invalid request: " + safeMessage);
            return Response.status(Status.BAD_REQUEST)
                    .entity(VerifyResponse.error(safeMessage, "IllegalArgumentException", attempt, budget))
                    .build();

        } catch (OutputParsingException e) {
            Log.error("LLM output parsing failed during verification for namespace: " + request.namespace(), e);
            activityEvents.requestFailed("Output parsing failure");
            return Response.status(Status.INTERNAL_SERVER_ERROR)
                    .entity(VerifyResponse.error("LLM returned unparsable output", "OutputParsingException", attempt, budget))
                    .build();

        } catch (TimeoutException e) {
            Log.error("Verification timed out for namespace: " + request.namespace(), e);
            activityEvents.requestFailed("Verification timed out");
            return Response.status(Status.GATEWAY_TIMEOUT)
                    .entity(VerifyResponse.error("Verification timed out", "TimeoutException", attempt, budget))
                    .build();

        } catch (Exception e) {
            String safeMessage = HoldoutSanitizer.sanitize(e.getMessage(), redacted);
            Log.error("Verification failed for namespace: " + request.namespace(), e);
            activityEvents.requestFailed(safeMessage);
            return Response.status(Status.INTERNAL_SERVER_ERROR)
                    .entity(VerifyResponse.error("Error: " + safeMessage, e.getClass().getSimpleName(), attempt, budget))
                    .build();
        }
    }
}
