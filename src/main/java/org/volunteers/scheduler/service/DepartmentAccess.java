package org.volunteers.scheduler.service;

import java.util.*;
import static org.volunteers.scheduler.service.EventPermission.*;
import org.volunteers.scheduler.model.Volunteer;
import org.volunteers.scheduler.model.Event;
import org.volunteers.scheduler.model.Volunteer.Role;

public record DepartmentAccess(boolean admin, Map<Column, Set<Long>> roles, Matrix matrix) {
    public static final DepartmentAccess FULL = new DepartmentAccess(true, Map.of(Column.OWNER, Set.of()), new Matrix(Set.of(), List.of(Column.values())));

    public boolean allows(EventPermission permission) {
        if (roles.isEmpty()) return switch (permission) {
            case VIEW_EVENTS, VIEW_DEPARTMENTS, VIEW_PEOPLE, VIEW_SCHEDULE, REPORTS, CSV, BACKUP ->
                    matrix.enabled(Column.VOLUNTEER, permission);
            default -> false;
        };
        return roles.keySet().stream().anyMatch(role -> matrix.enabled(role, permission));
    }
    public boolean has(String permission) { return allows(EventPermission.valueOf(permission)); }
    public boolean canEditOrganization(Event event) {
        return event.getType() == Event.Type.REGIONAL_CONVENTION
                && (roles.containsKey(Column.OWNER) || roles.containsKey(Column.COMMITTEE));
    }
    private boolean within(Long id, EventPermission permission) {
        return roles.entrySet().stream().anyMatch(entry -> matrix.enabled(entry.getKey(), permission)
                && switch (entry.getKey()) {
                    case OWNER, ADMIN, COMMITTEE -> true;
                    case CAPTAIN -> permission != ANNOUNCE || (id != null && entry.getValue().contains(id));
                    default -> id != null && entry.getValue().contains(id);
                });
    }
    public boolean canCreate() { return allows(CREATE_DEPT); }
    public boolean canEdit(Long id) { return within(id, EDIT_DEPT); }
    public boolean canDelete(Long id) { return within(id, DELETE_DEPT); }
    public boolean canAnnounce(Long id) { return within(id, ANNOUNCE); }
    public boolean canLead(Long id) { return within(id, OVERSEER) && within(id, ASSISTANT_OVERSEER); }
    public boolean canAssign(Long id) {
        return Arrays.stream(Role.values()).anyMatch(role -> canChange(id, role));
    }
    public boolean canChange(Long id, Role role) {
        return role != Role.ADMIN && within(id, EventPermission.valueOf(role.name()));
    }
    public boolean canDeleteVolunteer(Volunteer v) {
        return allows(DELETE_PERSON) && (allows(ADMINISTER) || !v.isEventLeader())
                && v.getDepartmentRoles().entrySet().stream().allMatch(e -> canChange(e.getKey().getId(), e.getValue()));
    }
}
