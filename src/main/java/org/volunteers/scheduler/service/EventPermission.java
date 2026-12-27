package org.volunteers.scheduler.service;

import java.util.*;
import org.volunteers.scheduler.model.Event;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public enum EventPermission {
    VIEW_EVENTS("Events", "View this event", DefaultRoles.ALL, true),
    CREATE_EVENT("Events", "Create events", DefaultRoles.ADMINS, true),
    EDIT_EVENT("Events", "Edit event details", DefaultRoles.MANAGERS),
    DELETE_EVENT("Events", "Delete event", DefaultRoles.ADMINS, true),
    GLOBAL("Events", "Manage all events globally", DefaultRoles.OWNER_ONLY, true),
    VIEW_DEPARTMENTS("Departments", "View departments", DefaultRoles.ALL, true),
    CREATE_DEPT("Departments", "Create departments", DefaultRoles.DEPARTMENT_CREATORS),
    EDIT_DEPT("Departments", "Edit departments", DefaultRoles.MANAGERS),
    DELETE_DEPT("Departments", "Delete departments", DefaultRoles.LEADERS),
    VIEW_PEOPLE("Volunteers", "View volunteers", DefaultRoles.ALL, true),
    ADD_PERSON("Volunteers", "Add volunteers", DefaultRoles.MANAGERS),
    EDIT_PERSON("Volunteers", "Edit other volunteers", DefaultRoles.MANAGERS),
    DELETE_PERSON("Volunteers", "Delete volunteers", DefaultRoles.MANAGERS),
    ADMINISTER("Volunteers", "Appoint, edit or remove administrators", DefaultRoles.ADMINS, true),
    IMPORT("Volunteers", "Import volunteers", DefaultRoles.MANAGERS),
    TRANSFER("Volunteers", "Transfer between administered events", DefaultRoles.ADMINS, true),
    SELF("Volunteers", "Edit own profile", DefaultRoles.PARTICIPANTS, true),
    OVERSEER("Role assignment", "Assign Overseer", DefaultRoles.LEADERS),
    ASSISTANT_OVERSEER("Role assignment", "Assign Assistant Overseer", DefaultRoles.LEADERS),
    CAPTAIN("Role assignment", "Assign Captain", DefaultRoles.MANAGERS),
    KEY_MAN("Role assignment", "Assign Key Man", DefaultRoles.MANAGERS),
    VOLUNTEER("Role assignment", "Assign Volunteer", DefaultRoles.MANAGERS),
    VIEW_SCHEDULE("Schedule", "View schedules", DefaultRoles.ALL, true),
    CREATE_SHIFT("Schedule", "Create shifts", DefaultRoles.MANAGERS),
    EDIT_SHIFT("Schedule", "Edit shifts", DefaultRoles.MANAGERS),
    DELETE_SHIFT("Schedule", "Delete shifts", DefaultRoles.MANAGERS),
    ASSIGN("Schedule", "Assign, remove and batch assign volunteers", DefaultRoles.MANAGERS),
    REPORTS("Reports and backups", "View reports", DefaultRoles.ALL),
    CSV("Reports and backups", "Download CSV reports", DefaultRoles.ALL),
    BACKUP("Reports and backups", "Download full event backups", DefaultRoles.ALL),
    REFRESH("Reports and backups", "Refresh backup snapshot", DefaultRoles.MANAGERS),
    RESTORE("Reports and backups", "Restore backups", DefaultRoles.ADMINS, true),
    RECEIVE("Communication and monitoring", "Receive and acknowledge department notifications", DefaultRoles.ALL, true),
    ANNOUNCE("Communication and monitoring", "Send department announcements", DefaultRoles.LEADERS),
    BROADCAST("Communication and monitoring", "Send owner-only broadcasts", DefaultRoles.OWNER_ONLY, true),
    LOGS("Communication and monitoring", "Access app-wide activity logs", DefaultRoles.LEADERS),
    PERMISSIONS("Administration", "Manage permissions", DefaultRoles.ADMINS, true);

    public enum Column {
        OWNER("App Owner"), ADMIN("Event Admin"), COMMITTEE("Convention Committee"), OVERSEER("Overseer"),
        ASSISTANT_OVERSEER("Assistant Overseer"), CAPTAIN("Captain"),
        KEY_MAN("Key Man"), VOLUNTEER("Volunteer");
        public final String label;
        Column(String label) { this.label = label; }
        public static List<Column> forEvent(Event event) {
            return Arrays.stream(values()).filter(role -> role != COMMITTEE
                    || event.getType() == Event.Type.REGIONAL_CONVENTION).toList();
        }
    }

    private enum DefaultRoles {
        ALL(Column.values()),
        MANAGERS(Column.OWNER, Column.ADMIN, Column.OVERSEER, Column.ASSISTANT_OVERSEER, Column.CAPTAIN),
        LEADERS(Column.OWNER, Column.ADMIN, Column.OVERSEER, Column.ASSISTANT_OVERSEER),
        DEPARTMENT_CREATORS(Column.OWNER, Column.ADMIN, Column.CAPTAIN),
        ADMINS(Column.OWNER, Column.ADMIN),
        OWNER_ONLY(Column.OWNER),
        PARTICIPANTS(Column.ADMIN, Column.OVERSEER, Column.ASSISTANT_OVERSEER, Column.CAPTAIN, Column.KEY_MAN, Column.VOLUNTEER);

        final Set<Column> roles;
        DefaultRoles(Column... roles) {
            var members = EnumSet.noneOf(Column.class);
            Collections.addAll(members, roles);
            if (members.contains(Column.ADMIN)) members.add(Column.COMMITTEE);
            this.roles = Set.copyOf(members);
        }
    }

    public final String group, label;
    private final DefaultRoles defaults;
    private final boolean fixed;
    EventPermission(String group, String label, DefaultRoles defaults) { this(group, label, defaults, false); }
    EventPermission(String group, String label, DefaultRoles defaults, boolean fixed) {
        this.group = group; this.label = label; this.defaults = defaults; this.fixed = fixed;
    }
    public boolean editable(Column role, boolean owner) {
        if (role == Column.OWNER || this == GLOBAL || this == BROADCAST) return false;
        if (owner) return this != LOGS || defaults.roles.contains(role);
        if (fixed) return false;
        return switch (this) {
            case CREATE_DEPT, DELETE_DEPT, OVERSEER, ASSISTANT_OVERSEER, LOGS,
                    EDIT_DEPT, CAPTAIN, KEY_MAN, VOLUNTEER -> defaults.roles.contains(role);
            default -> true;
        };
    }
    public String key(Column role) { return role.name() + "." + name(); }

    public record Matrix(Set<String> overrides, List<Column> columns) {
        public Matrix(Event event) {
            this(Set.copyOf(Arrays.asList(event.getPermissionOverrides().split(","))), Column.forEvent(event));
        }
        public boolean enabled(Column role, EventPermission permission) {
            if (role == Column.OWNER) return true;
            if (role == Column.COMMITTEE) {
                if (!columns.contains(role)) return false;
                // Before the first convention save, inherit any existing Admin customizations.
                if (!overrides.contains("COMMITTEE")) return enabled(Column.ADMIN, permission);
            }
            boolean standard = permission.defaults.roles.contains(role);
            return permission.editable(role, true) && overrides.contains(permission.key(role)) ? !standard : standard;
        }
        public String updated(Set<String> checked, boolean owner) {
            var remaining = new HashSet<>(checked);
            var next = new TreeSet<String>();
            if (columns.contains(Column.COMMITTEE)) next.add("COMMITTEE");
            for (var permission : values()) for (var role : columns) {
                String key = permission.key(role);
                boolean enabled = permission.editable(role, owner) ? remaining.remove(key) : enabled(role, permission);
                if (enabled != permission.defaults.roles.contains(role)) next.add(key);
            }
            if (!remaining.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            return String.join(",", next);
        }
    }
}
