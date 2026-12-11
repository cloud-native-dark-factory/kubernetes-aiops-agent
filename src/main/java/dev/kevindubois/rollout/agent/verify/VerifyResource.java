package dev.kevindubois.rollout.agent.verify;

import dev.kevindubois.rollout.agent.analysis.FactoryDecisionPolicy;
import dev.kevindubois.rollout.agent.observability.ActivityEvents;
import dev.langchain4j.service.output.OutputParsingException;
import io.quarkus.logging.Log;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import java.util.concurrent.TimeoutException;

/**
 * CI-agnostic REST endpoint ({@code POST /verify}) for verifying ephemeral
 * preview deployments against {@code dark-factory-spec.yaml} and optional
 * sealed holdout results.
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
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response verify(VerifyRequest request) {
        int attempt = request != null ? request.attempt() : 0;
        int budget = (request != null && request.repairBudget() != null)
                ? Math.max(0, request.repairBudget())
                : decisionPolicy.defaultRepairBudget();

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
            Log.warnf("Invalid verification request for namespace=%s: %s", request.namespace(), e.getMessage());
            activityEvents.requestFailed("Invalid request: " + e.getMessage());
            return Response.status(Status.BAD_REQUEST)
                    .entity(VerifyResponse.error(e.getMessage(), "IllegalArgumentException", attempt, budget))
                    .build();

        } catch (OutputParsingException e) {
            Log.error("LLM output parsing failed during verification for namespace: " + request.namespace(), e);
            activityEvents.requestFailed("Output parsing: " + e.getMessage());
            return Response.status(Status.INTERNAL_SERVER_ERROR)
                    .entity(VerifyResponse.error("LLM returned unparsable output", "OutputParsingException", attempt, budget))
                    .build();

        } catch (TimeoutException e) {
            Log.error("Verification timed out for namespace: " + request.namespace(), e);
            activityEvents.requestFailed("Timeout: " + e.getMessage());
            return Response.status(Status.GATEWAY_TIMEOUT)
                    .entity(VerifyResponse.error("Verification timed out", "TimeoutException", attempt, budget))
                    .build();

        } catch (Exception e) {
            Log.error("Verification failed for namespace: " + request.namespace(), e);
            activityEvents.requestFailed(e.getMessage());
            return Response.status(Status.INTERNAL_SERVER_ERROR)
                    .entity(VerifyResponse.error("Error: " + e.getMessage(), e.getClass().getSimpleName(), attempt, budget))
                    .build();
        }
    }
}
