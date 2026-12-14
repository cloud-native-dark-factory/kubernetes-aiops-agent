package dev.kevindubois.rollout.agent.observability;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;

import java.util.List;

@Path("/events")
public class ActivityEventsResource {

    @Inject
    ActivityEventStore eventStore;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public List<ActivityEvent> getEvents(@QueryParam("since") Long sinceId) {
        if (sinceId != null) {
            return eventStore.getEventsSince(sinceId);
        }
        return eventStore.getEvents();
    }
}
