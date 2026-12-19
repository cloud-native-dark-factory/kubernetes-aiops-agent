package dev.kevindubois.rollout.agent.experiment;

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

import java.util.concurrent.TimeoutException;

/**
 * REST endpoint ({@code POST /experiment/evaluate}) for two-variant A/B experiment
 * winner evaluation backed by deterministic Prometheus conversion statistics and
 * System One health/sufficiency checks.
 */
@Path("/experiment")
public class ExperimentResource {

    @Inject
    ExperimentService experimentService;

    @Inject
    ActivityEvents activityEvents;

    @POST
    @Path("/evaluate")
    @RunOnVirtualThread
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response evaluate(ExperimentRequest request) {
        if (request == null || request.namespace() == null || request.namespace().isBlank()) {
            return Response.status(Status.BAD_REQUEST)
                    .entity(ExperimentResponse.error("namespace is required"))
                    .build();
        }

        Log.infof("Received experiment evaluation request for namespace=%s (finalMeasurement=%s)",
                request.namespace(), request.isFinalMeasurement());
        activityEvents.requestStarted("Experiment evaluate namespace: " + request.namespace());

        try {
            ExperimentResponse response = experimentService.evaluate(request);
            return Response.ok(response).build();

        } catch (IllegalArgumentException e) {
            Log.warnf("Invalid experiment evaluation request for namespace=%s: %s",
                    request.namespace(), e.getMessage());
            activityEvents.requestFailed("Invalid request: " + e.getMessage());
            return Response.status(Status.BAD_REQUEST)
                    .entity(ExperimentResponse.error(e.getMessage()))
                    .build();

        } catch (OutputParsingException e) {
            Log.error("LLM output parsing failed during experiment evaluation for namespace: " + request.namespace(), e);
            activityEvents.requestFailed("Output parsing failure");
            return Response.status(Status.INTERNAL_SERVER_ERROR)
                    .entity(ExperimentResponse.error("LLM returned unparsable output"))
                    .build();

        } catch (TimeoutException e) {
            Log.error("Experiment evaluation timed out for namespace: " + request.namespace(), e);
            activityEvents.requestFailed("Experiment evaluation timed out");
            return Response.status(Status.GATEWAY_TIMEOUT)
                    .entity(ExperimentResponse.error("Experiment evaluation timed out"))
                    .build();

        } catch (Exception e) {
            Log.error("Experiment evaluation failed for namespace: " + request.namespace(), e);
            activityEvents.requestFailed(e.getMessage());
            return Response.status(Status.INTERNAL_SERVER_ERROR)
                    .entity(ExperimentResponse.error("Error: " + e.getMessage()))
                    .build();
        }
    }
}
