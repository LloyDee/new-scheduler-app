package org.volunteers.scheduler.service;

import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.volunteers.scheduler.model.Event;
import org.volunteers.scheduler.repository.Events;

/** Share the bounded switcher result across the header and read-only page queries. */
public record RequestEvents(long active, List<Event> choices) {
    private static final String KEY = RequestEvents.class.getName();

    private static jakarta.servlet.http.HttpServletRequest request() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                && "GET".equals(attrs.getRequest().getMethod())) return attrs.getRequest();
        return null;
    }

    static Event load(Events events, long id) {
        var request = request();
        if (request == null) return events.findById(id).orElse(null);
        if (!(request.getAttribute(KEY) instanceof RequestEvents loaded) || loaded.active != id) {
            var choices = events.switcher(id, PageRequest.of(0, 25));
            request.setAttribute(KEY, new RequestEvents(id, choices));
        }
        return current(id);
    }

    static Event current(long id) {
        var request = request();
        if (request == null || !(request.getAttribute(KEY) instanceof RequestEvents loaded) || loaded.active != id)
            return null;
        return loaded.choices.stream().filter(e -> e.getId().equals(id)).findFirst().orElse(null);
    }

    public static List<Event> switcherChoices() {
        var request = request();
        return request != null && request.getAttribute(KEY) instanceof RequestEvents loaded
                ? loaded.choices : List.of();
    }
}
