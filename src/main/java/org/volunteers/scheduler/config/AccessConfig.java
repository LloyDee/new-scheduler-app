package org.volunteers.scheduler.config;

import jakarta.annotation.Nonnull;
import jakarta.servlet.http.*;
import java.util.*;
import java.util.regex.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.*;
import org.springframework.web.servlet.config.annotation.*;
import org.volunteers.scheduler.service.PhoneAccess;
import org.volunteers.scheduler.service.BackupService;
import static org.volunteers.scheduler.service.EventPermission.*;

@Configuration
public class AccessConfig implements WebMvcConfigurer {
    private final PhoneAccess access;
    public AccessConfig(PhoneAccess access) { this.access = access; }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(@Nonnull HttpServletRequest request, @Nonnull HttpServletResponse response, @Nonnull Object handler) throws Exception {
                String path = org.springframework.web.util.UrlPathHelper.defaultInstance.getPathWithinApplication(request);
                if (path.matches("/(login|signup|error)") || path.startsWith("/css/") || path.startsWith("/js/") || path.startsWith("/images/")) return true;
                HttpSession session = request.getSession(false);
                if (!access.signedIn(session)) { response.sendRedirect(request.getContextPath() + "/login"); return false; }
                Matcher match = Pattern.compile("^/events/(\\d+)(?:/.*)?$").matcher(path);
                Long eventId = match.matches() ? Long.valueOf(match.group(1)) : session == null ? null : (Long) session.getAttribute("activeEvent");
                boolean manager = access.canManage(session, eventId);
                if (match.matches() && !access.departmentAccess(session, eventId).allows(VIEW_EVENTS)) {
                    response.sendError(403); return false;
                }
                if (path.equals("/events/save") || path.equals("/events")) {
                    String id = request.getParameter(path.equals("/events") ? "edit" : "id");
                    try { manager = id == null || id.isBlank() ? access.canCreateEvent(session)
                            : access.departmentAccess(session, Long.parseLong(id)).allows(VIEW_EVENTS)
                              && access.departmentAccess(session, Long.parseLong(id)).allows(EDIT_EVENT); }
                    catch (NumberFormatException ex) { response.sendError(400); return false; }
                }
                boolean restrictedTools = path.equals("/logs");
                if (restrictedTools && !access.canManageLogsAndNotifications(session, eventId)) {
                    response.sendError(403); return false;
                }
                boolean safe = Set.of("GET", "HEAD", "OPTIONS").contains(request.getMethod());
                // Keep the authorization decision and Spring's scalar binding unambiguous.
                for (String parameter : List.of("id", "edit", "create", "type")) {
                    String[] values = request.getParameterValues(parameter);
                    if (request.getParameter(parameter + "[]") != null || (values != null && values.length > 1)) {
                        response.sendError(400); return false;
                    }
                }
                boolean personal = path.equals("/logout") || path.equals("/settings") || path.equals("/api/notifications/read")
                    || path.matches("/api/notifications/\\d+/acknowledge")
                    || path.equals("/api/device-visits") || path.matches("/events/\\d+/select");
                boolean ownEdit = false;
                if (path.matches("/events/\\d+/volunteers/save") || (safe && path.matches("/events/\\d+/volunteers"))) {
                    String id = request.getParameter(safe ? "edit" : "id");
                    try {
                        if (id != null && access.ids(session).contains(Long.valueOf(id))) {
                            if (!access.departmentAccess(session, eventId).allows(SELF)) {
                                response.sendError(403); return false;
                            }
                            ownEdit = true;
                        }
                    } catch (NumberFormatException ignored) { }
                }
                boolean edit = request.getParameter("edit") != null;
                boolean create = Set.of("true","on","yes","1").contains(Objects.toString(request.getParameter("create"), "").strip().toLowerCase(Locale.ROOT));
                boolean editor = edit || create;
                if (handler instanceof org.springframework.web.method.HandlerMethod method && eventId != null) {
                    String action = method.getBeanType().getSimpleName() + "." + method.getMethod().getName();
                    boolean add = Objects.toString(request.getParameter("id"), "").isBlank();
                    var view = switch (action) {
                        case "ScheduleController.schedule", "DialogController.shift", "DialogController.options" -> VIEW_SCHEDULE;
                        case "VolunteerController.volunteers", "DialogController.volunteer" -> VIEW_PEOPLE;
                        case "DepartmentController.departments", "DialogController.department" -> VIEW_DEPARTMENTS;
                        default -> null;
                    };
                    if (view != null && !access.departmentAccess(session, eventId).allows(view) && !ownEdit) {
                        response.sendError(403); return false;
                    }
                    var permission = switch (action) {
                        case "EventController.deleteEvent" -> DELETE_EVENT;
                        case "EventController.savePermissions" -> PERMISSIONS;
                        case "OrganizationController.save" -> ADMINISTER;
                        case "ReportController.restoreBackup" -> RESTORE;
                        case "VolunteerTransferController.form", "VolunteerTransferController.confirm" -> TRANSFER;
                        case "DepartmentController.departments" -> edit ? EDIT_DEPT : create ? CREATE_DEPT : null;
                        case "DepartmentController.saveDepartment" -> add ? CREATE_DEPT : EDIT_DEPT;
                        case "DepartmentController.deleteDepartment" -> DELETE_DEPT;
                        case "ScheduleController.schedule" -> edit ? EDIT_SHIFT : create ? CREATE_SHIFT : null;
                        case "ScheduleController.saveShift" -> add ? CREATE_SHIFT : EDIT_SHIFT;
                        case "ScheduleController.deleteShift" -> DELETE_SHIFT;
                        case "ScheduleController.assign", "ScheduleController.assignBatch", "ScheduleController.updateAssignments",
                                "ScheduleController.unassign", "DialogController.options" -> ASSIGN;
                        case "VolunteerController.volunteers" -> edit ? EDIT_PERSON : create ? ADD_PERSON : null;
                        case "VolunteerController.saveVolunteer" -> add ? ADD_PERSON : EDIT_PERSON;
                        case "VolunteerController.deleteVolunteer" -> DELETE_PERSON;
                        case "VolunteerController.importVolunteers" -> IMPORT;
                        case "AnnouncementController.send" -> ANNOUNCE;
                        case "ReportController.refreshBackup" -> REFRESH;
                        case "ReportController.reports", "ReportController.csv" -> {
                            String type = Objects.toString(request.getParameter("type"), "");
                            yield "backup".equals(type) || BackupService.supports(type) ? BACKUP
                                    : action.endsWith(".csv") ? CSV : REPORTS;
                        }
                        default -> null;
                    };
                    if (permission != null) {
                        manager = access.departmentAccess(session, eventId).allows(permission);
                        if (!manager && !(permission == EDIT_PERSON && ownEdit)) {
                            response.sendError(403); return false;
                        }
                    }
                }
                if ((!safe && !personal && !manager && !ownEdit) || (safe && editor && !manager && !ownEdit)) {
                    response.sendError(403); return false;
                }
                response.setHeader("Cache-Control", "no-store");
                return true;
            }
        });
    }
}
