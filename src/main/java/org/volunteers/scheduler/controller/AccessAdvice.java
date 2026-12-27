package org.volunteers.scheduler.controller;
import jakarta.servlet.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.ui.Model;
import org.volunteers.scheduler.service.PhoneAccess;
@ControllerAdvice
public class AccessAdvice {
    private final PhoneAccess access;
    public AccessAdvice(PhoneAccess access) {
        this.access = access;
    }
    @ModelAttribute void access(Model model, HttpServletRequest request, HttpSession session, HttpServletResponse response) {
        response.addHeader("Vary", "X-Scheduler-Section");
        model.addAttribute("sectionRequest", "GET".equals(request.getMethod())
            && "main".equals(request.getHeader("X-Scheduler-Section")));
        Object handler = request.getAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
        if (handler instanceof org.springframework.web.method.HandlerMethod method
                && (method.hasMethodAnnotation(ResponseBody.class)
                    || method.getBeanType().isAnnotationPresent(RestController.class))) return;
        if (handler instanceof org.springframework.web.method.HandlerMethod method
                && method.getBeanType() == DialogController.class) {
            model.addAttribute("ownVolunteerIds", access.ids(session));
            return;
        }
        Long eventId = (Long) session.getAttribute("activeEvent");
        var matcher = java.util.regex.Pattern.compile("^/events/(\\d+)(?:/.*)?$")
                .matcher(org.springframework.web.util.UrlPathHelper.defaultInstance.getPathWithinApplication(request));
        if (matcher.matches()) eventId = Long.valueOf(matcher.group(1));
        boolean listing = handler instanceof org.springframework.web.method.HandlerMethod h
                && h.getBeanType() == EventController.class && h.getMethod().getName().equals("events");
        boolean logs = handler instanceof org.springframework.web.method.HandlerMethod h && h.getBeanType() == LogsController.class;
        var header = eventId == null || listing ? null : logs && !access.isAppOwner(session)
                ? access.membershipEvent(session, eventId) : access.requestEvent(eventId);
        model.addAttribute("headerEvent", header);
        if (session.getAttribute(PhoneAccess.SESSION) != null) {
            var choices = org.volunteers.scheduler.service.RequestEvents.switcherChoices();
            if (logs && choices.isEmpty() && header != null) choices = java.util.List.of(header);
            model.addAttribute("switcherEvents", choices.stream()
                    .filter(e -> access.scopeFor(session, e).has("VIEW_EVENTS")).toList());
        }
        model.addAttribute("ownVolunteerIds", access.ids(session));
        model.addAttribute("isAppOwner", access.isAppOwner(session));
        var scope = header == null ? null : access.scopeFor(session, header);
        model.addAttribute("canAdminister", scope != null && scope.has("ADMINISTER"));
        model.addAttribute("canEditPermissions", scope != null && scope.has("PERMISSIONS"));
        model.addAttribute("canViewOrganization", scope != null && scope.has("VIEW_PEOPLE") && scope.has("VIEW_DEPARTMENTS"));
        model.addAttribute("canManageLogsAndNotifications", scope == null ? access.canManageLogsAndNotifications(session, null) : scope.has("LOGS"));
        model.addAttribute("canAnnounce", scope != null && scope.has("ANNOUNCE"));
        model.addAttribute("canManage", access.canManage(session, eventId));
        model.addAttribute("canCreateEvent", access.canCreateEvent(session));
        if (scope != null) model.addAttribute("departmentAccess", scope);
        String name = access.displayName(session);
        model.addAttribute("currentUserFirstName", name == null || name.isBlank() ? null : name.strip().split("\\s+", 2)[0]);
        Long volunteerId = eventId == null ? null : access.ownVolunteerId(session, eventId);
        if (volunteerId != null) {
            model.addAttribute("currentVolunteerId", volunteerId);
            model.addAttribute("currentVolunteerUrl", "/events/" + eventId + "/volunteers?view=" + volunteerId);
        }
        model.addAttribute("deviceVisitKey", java.util.UUID.nameUUIDFromBytes(
            (session.getId() + ":" + session.getAttribute(PhoneAccess.SESSION))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString());
        model.addAttribute("signup", false);
    }
}
