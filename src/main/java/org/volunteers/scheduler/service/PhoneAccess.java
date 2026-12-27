package org.volunteers.scheduler.service;

import java.util.*;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestAttributes;
import org.volunteers.scheduler.model.*;
import org.volunteers.scheduler.repository.*;

@Service
public class PhoneAccess {
    public static final String SESSION = "loginPhone";
    private final Volunteers volunteers;
    private final Events events;
    private final SchedulerService scheduler;
    public PhoneAccess(Volunteers volunteers, Events events, SchedulerService scheduler, OwnerIdentity ownerIdentity) {
        this.volunteers = volunteers; this.events = events; this.scheduler = scheduler; this.ownerIdentity = ownerIdentity;
    }
    private final OwnerIdentity ownerIdentity;
    public boolean isOwnerPhone(String phone) { return ownerIdentity.matches(phone); }
    public boolean isAppOwner(HttpSession session) {
        return session != null && isOwnerPhone((String) session.getAttribute(SESSION));
    }
    public boolean canAdminister(HttpSession session, Long eventId) {
        return isAppOwner(session) || permissions(session).stream()
            .anyMatch(row -> Objects.equals(row.getEventId(), eventId) && eventRole(row) != null);
    }
    private EventPermission.Column eventRole(Volunteers.AccessRow row) {
        if (row.getEventAdministrator()) return EventPermission.Column.ADMIN;
        if (row.getCommittee() && row.getAccessEvent().getType() == Event.Type.REGIONAL_CONVENTION)
            return EventPermission.Column.COMMITTEE;
        return null;
    }
    public Volunteer saveManagedVolunteer(long eventId, Long id, Map<String,String> input, HttpSession session) {
        var scope = departmentAccess(session, eventId);
        if (!scope.allows(id == null ? EventPermission.ADD_PERSON : EventPermission.EDIT_PERSON))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
        return scheduler.saveVolunteer(eventId, id, input, scope);
    }
    public void deleteManagedVolunteer(long eventId, long id, HttpSession session) {
        scheduler.deleteVolunteer(eventId, id, departmentAccess(session, eventId));
    }
    public boolean canCreateEvent(HttpSession session) {
        if (isAppOwner(session)) return true;
        return permissions(session).stream().anyMatch(row -> {
            var role = eventRole(row);
            if (role == null) role = row.getRole() == null || row.getRole() == Volunteer.Role.ADMIN ? EventPermission.Column.VOLUNTEER
                    : EventPermission.Column.valueOf(row.getRole().name());
            var matrix = new EventPermission.Matrix(row.getAccessEvent());
            return matrix.enabled(role, EventPermission.VIEW_EVENTS) && matrix.enabled(role, EventPermission.CREATE_EVENT);
        });
    }
    public boolean canReceive(HttpSession session, long eventId) {
        var event = membershipEvent(session, eventId);
        if (event == null) return false;
        var scope = scopeFor(session, event);
        return scope.allows(EventPermission.VIEW_EVENTS) && scope.allows(EventPermission.RECEIVE);
    }
    public Event membershipEvent(HttpSession session, long id) {
        return permissions(session).stream().filter(row -> row.getEventId().equals(id))
                .map(Volunteers.AccessRow::getAccessEvent).findFirst().orElse(null);
    }
    private RequestAttributes activeRequest() {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest().getMethod() == null || servlet.getRequest().getMethod().isBlank()) return null;
        return attributes;
    }
    public Event requestEvent(long eventId) {
        var attributes = activeRequest();
        String key = Event.class.getName() + eventId;
        if (attributes != null && attributes.getAttribute(key, RequestAttributes.SCOPE_REQUEST) instanceof Event event)
            return event;
        var event = RequestEvents.load(events, eventId);
        if (attributes != null && event != null) attributes.setAttribute(key, event, RequestAttributes.SCOPE_REQUEST);
        return event;
    }
    public DepartmentAccess departmentAccess(HttpSession session, long eventId) {
        var attributes = activeRequest();
        String key = DepartmentAccess.class.getName() + eventId + "." + (session == null ? "" : session.getAttribute(SESSION));
        if (attributes != null && attributes.getAttribute(key, RequestAttributes.SCOPE_REQUEST) instanceof DepartmentAccess scope)
            return scope;
        var event = requestEvent(eventId);
        if (event == null) throw SchedulerService.notFound();
        var scope = scopeFor(session, event);
        if (attributes != null) attributes.setAttribute(key, scope, RequestAttributes.SCOPE_REQUEST);
        return scope;
    }
    public DepartmentAccess scopeFor(HttpSession session, Event event) {
        Map<EventPermission.Column, Set<Long>> roles = new EnumMap<>(EventPermission.Column.class);
        var leader = isAppOwner(session) ? EventPermission.Column.OWNER : permissions(session).stream()
                .filter(row -> Objects.equals(row.getEventId(), event.getId()))
                .map(this::eventRole).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(null);
        boolean admin = leader != null;
        if (admin) roles.put(leader, Set.of());
        else for (var row : permissions(session)) {
            if (!Objects.equals(row.getEventId(), event.getId()) || row.getRole() == Volunteer.Role.ADMIN) continue;
            var role = row.getRole() == null ? EventPermission.Column.VOLUNTEER : EventPermission.Column.valueOf(row.getRole().name());
            roles.computeIfAbsent(role, ignored -> new HashSet<>()).add(row.getDepartmentId());
        }
        return new DepartmentAccess(admin, roles, new EventPermission.Matrix(event));
    }
    @Transactional
    public void savePermissions(HttpSession session, long eventId, long revision, Set<String> checked) {
        var event = events.lockForVolunteerUpdate(eventId).orElseThrow(SchedulerService::notFound);
        var scope = scopeFor(session, event);
        if (!scope.allows(EventPermission.PERMISSIONS) || !scope.allows(EventPermission.VIEW_EVENTS))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
        if (revision != event.getPermissionRevision())
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT);
        event.updatePermissions(new EventPermission.Matrix(event).updated(checked, isAppOwner(session)));
    }
    public static String normalize(String phone) {
        if (phone == null || !phone.matches("[+0-9() .-]+")) return "";
        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.length() == 11 && digits.startsWith("1")) digits = digits.substring(1);
        return digits.length() == 10 ? digits : "";
    }
    public List<Volunteer> matching(String phone) {
        String key = normalize(phone);
        if (key.isEmpty() || ownerIdentity.matches(key)) return List.of();
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet
                && Set.of("GET", "HEAD").contains(servlet.getRequest().getMethod())) {
            String cacheKey = PhoneAccess.class.getName() + ".matching." + key;
            Object cached = servlet.getRequest().getAttribute(cacheKey);
            if (cached instanceof List<?>) {
                @SuppressWarnings("unchecked") List<Volunteer> result = (List<Volunteer>) cached;
                return result;
            }
            List<Volunteer> result = volunteers.findByNormalizedPhone(key);
            servlet.getRequest().setAttribute(cacheKey, result);
            return result;
        }
        return volunteers.findByNormalizedPhone(key);
    }
    public boolean signedIn(HttpSession session) {
        return isAppOwner(session) || !permissions(session).isEmpty();
    }
    public Set<Long> ids(HttpSession session) {
        Set<Long> ids = new HashSet<>();
        permissions(session).forEach(row -> ids.add(row.getVolunteerId()));
        return ids;
    }
    public boolean canManage(HttpSession session, Long eventId) {
        return isAppOwner(session) || permissions(session).stream()
            .filter(row -> eventId == null || row.getEventId().equals(eventId))
            .anyMatch(row -> eventRole(row) != null || managementRole(row.getRole()));
    }
    public boolean canManageLogsAndNotifications(HttpSession session, Long eventId) {
        if (!signedIn(session)) return false;
        if (isAppOwner(session)) return true;
        return permissions(session).stream().filter(row -> eventId == null || row.getEventId().equals(eventId))
                .anyMatch(row -> scopeFor(session, row.getAccessEvent()).allows(EventPermission.LOGS));
    }
    public boolean canAnnounce(HttpSession session, long eventId, long departmentId) {
        return departmentAccess(session, eventId).canAnnounce(departmentId);
    }
    public Long department(HttpSession session, long eventId) {
        return permissions(session).stream().filter(row -> row.getEventId().equals(eventId))
            .map(Volunteers.AccessRow::getDepartmentId).filter(Objects::nonNull).min(Long::compareTo).orElse(null);
    }
    public Long ownVolunteerId(HttpSession session, long eventId) {
        return permissions(session).stream().filter(row -> row.getEventId().equals(eventId))
            .map(Volunteers.AccessRow::getVolunteerId).min(Long::compareTo).orElse(null);
    }
    public String displayName(HttpSession session) {
        Long active = session == null ? null : (Long) session.getAttribute("activeEvent");
        return permissions(session).stream().sorted(Comparator
            .comparing((Volunteers.AccessRow row) -> !Objects.equals(row.getEventId(), active))
            .thenComparing(Volunteers.AccessRow::getVolunteerId))
            .map(Volunteers.AccessRow::getName).filter(Objects::nonNull).findFirst().orElse(null);
    }
    private static boolean managementRole(Volunteer.Role role) {
        return role != null && Set.of(Volunteer.Role.OVERSEER,
            Volunteer.Role.ASSISTANT_OVERSEER, Volunteer.Role.CAPTAIN).contains(role);
    }
    private List<Volunteers.AccessRow> permissions(HttpSession session) {
        String key = session == null ? "" : normalize((String) session.getAttribute(SESSION));
        if (key.isEmpty() || ownerIdentity.matches(key)) return List.of();
        var attributes = activeRequest();
        String cacheKey = PhoneAccess.class.getName() + ".permissions." + key;
        if (attributes != null) {
            Object cached = attributes.getAttribute(cacheKey, RequestAttributes.SCOPE_REQUEST);
            if (cached instanceof List<?>) {
                @SuppressWarnings("unchecked") var rows = (List<Volunteers.AccessRow>) cached;
                return rows;
            }
        }
        var rows = volunteers.findAccessByPhone(key);
        if (attributes != null) attributes.setAttribute(cacheKey, rows, RequestAttributes.SCOPE_REQUEST);
        return rows;
    }
    @Transactional
    public Event saveEvent(Long id, Map<String, String> input, HttpSession session) {
        if (!(id == null ? canCreateEvent(session) : departmentAccess(session, id).allows(EventPermission.EDIT_EVENT)))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
        return scheduler.saveEvent(id, input, (String) session.getAttribute(SESSION));
    }
    @Transactional
    public Volunteer signup(long eventId, Map<String, String> input) {
        // Lock all event rows in a stable order to serialize global registration checks.
        events.findAll().stream().map(Event::getId).sorted().forEach(id -> events.lockForVolunteerUpdate(id));
        String phone = normalize(input.get("phone"));
        ownerIdentity.requireVolunteerPhone(phone);
        if (phone.isEmpty()) throw new IllegalArgumentException("Enter a valid 10-digit phone number.");
        if (!matching(phone).isEmpty()) throw new IllegalArgumentException("This phone number already exists. Please log in.");
        Map<String, String> safe = new HashMap<>(input);
        safe.keySet().removeIf(k -> k.startsWith("departmentRole_") || k.equals("eventAdministrator"));
        safe.put("departmentChoice", "none"); safe.put("phone", phone);
        return scheduler.saveVolunteer(eventId, null, safe);
    }
    @Transactional
    public void saveOwn(long eventId, long id, Map<String, String> input, HttpSession session) {
        if (!ids(session).contains(id)) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
        scheduler.volunteer(eventId, id);
        String phone = normalize(input.get("phone"));
        ownerIdentity.requireVolunteerPhone(phone);
        if (phone.isEmpty()) throw new IllegalArgumentException("Enter a valid 10-digit phone number.");
        Set<Long> own = ids(session);
        if (matching(phone).stream().anyMatch(other -> !own.contains(other.getId())))
            throw new IllegalArgumentException("This phone number already exists.");
        // Apply contact changes to the same person's event records without altering memberships.
        for (Volunteer record : matching((String) session.getAttribute(SESSION))) {
            record.setName(SchedulerService.required(input, "name", 160));
            record.setCongregation(SchedulerService.required(input, "congregation", 160));
            String email = input.getOrDefault("email", "").strip();
            if (email.length() > 254 || (!email.isEmpty() && !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")))
                throw new IllegalArgumentException("Enter a valid email address.");
            record.setEmail(email); record.setPhone("(" + phone.substring(0,3) + ")" + phone.substring(3,6) + "-" + phone.substring(6));
            String notes = input.getOrDefault("notes", "");
            if (notes.length() > 2000) throw new IllegalArgumentException("Notes are too long.");
            record.setNotes(notes);
            try { record.setPrivilege(Volunteer.Privilege.valueOf(input.getOrDefault("privilege", record.getPrivilege() == null ? "PUBLISHER" : record.getPrivilege().name()))); }
            catch (IllegalArgumentException ex) { throw new IllegalArgumentException("Choose a valid privilege."); }
            volunteers.save(record);
        }
        session.setAttribute(SESSION, phone);
    }
}
