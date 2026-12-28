package org.volunteers.scheduler.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ResponseStatusException;
import org.volunteers.scheduler.model.*;
import org.volunteers.scheduler.repository.*;
import static org.volunteers.scheduler.model.ChartPosition.Group.*;

@Service
public class OrganizationService {
    public record Line(String label, String text) {}
    public record Cell(String heading, List<Line> lines, int rowSpan) {
        public Cell(String heading, List<Line> lines) {
            this(heading, lines, 1);
        }
    }
    public record Section(String title, int columns, boolean centered, List<Cell> cells) {}
    public record Chart(String title, String subtitle, String generated, List<Section> sections) {}

    private final Volunteers volunteers;
    private final Departments departments;
    private final Events events;
    private final OwnerIdentity owner;

    public OrganizationService(Volunteers volunteers, Departments departments, Events events, OwnerIdentity owner) {
        this.volunteers = volunteers;
        this.departments = departments;
        this.events = events;
        this.owner = owner;
    }

    public List<Volunteer> participants(long eventId) {
        return volunteers.findByEventIdOrderByNameAscIdAsc(eventId).stream()
                .filter(v -> !v.isParticipationEnded() && !owner.matches(v.getPhone())).toList();
    }

    public record DepartmentRow(Long id, String name, boolean overrideLeader, boolean overrideAssistants,
                                List<Volunteer> leaders, List<Volunteer> assistants) {}

    public List<DepartmentRow> chartDepartments(long eventId, List<Volunteer> candidates) {
        return departments.findByEventIdOrderByNameAscIdAsc(eventId).stream()
                .map(d -> new DepartmentRow(d.getId(), d.getName(), d.getChartOverseer() != null,
                        d.getChartAssistants() != null,
                        assigned(candidates, d, Volunteer.Role.OVERSEER, d.getChartOverseer()),
                        assigned(candidates, d, Volunteer.Role.ASSISTANT_OVERSEER, d.getChartAssistants())))
                .toList();
    }

    private static List<Volunteer> assigned(List<Volunteer> candidates, Department department,
                                            Volunteer.Role role, String override) {
        if (override != null) {
            var ids = new HashSet<>(Arrays.asList(override.split(",")));
            return candidates.stream().filter(v -> ids.contains(v.getId().toString())).toList();
        }
        return candidates.stream().filter(v -> v.getDepartmentRoles().entrySet().stream()
                .anyMatch(e -> e.getKey().getId().equals(department.getId()) && e.getValue() == role)).toList();
    }

    @Transactional(readOnly = true)
    public Chart chart(Event event) {
        boolean convention = event.getType() == Event.Type.REGIONAL_CONVENTION;
        var candidates = participants(event.getId());
        var depts = chartDepartments(event.getId(), candidates);
        var positions = new EnumMap<ChartPosition, List<String>>(ChartPosition.class);
        for (var v : candidates) {
            String name = v.getName();
            for (var p : v.getChartPositions()) {
                if (p.group == COMMITTEE && !v.isCommittee()) continue;
                positions.computeIfAbsent(p, ignored -> new ArrayList<>()).add(name);
            }
        }
        var sections = new ArrayList<Section>();
        if (convention) {
            sections.add(positionSection(COMMITTEE, positions));
            sections.add(positionSection(ASSISTANTS, positions));
        }
        List<Cell> cells = new ArrayList<>();
        for (var dept : depts) {
            var lines = new ArrayList<Line>();
            dept.leaders().forEach(v -> lines.add(new Line("Overseer", v.getName())));
            if (lines.isEmpty()) lines.add(new Line("Overseer", "Unassigned"));
            dept.assistants().forEach(v -> lines.add(new Line("Assistant", v.getName())));
            cells.add(new Cell(dept.name(), lines));
        }
        if (convention) cells = conventionLayout(cells);
        if (cells.isEmpty()) cells.add(new Cell("", List.of(new Line("", "No departments assigned yet."))));
        sections.add(new Section("Department Overseers and Assistants", depts.isEmpty() ? 1 : 3, false, cells));
        if (convention) sections.add(positionSection(DUTIES, positions));
        String date = event.getStartDate().format(DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH));
        String subtitle = String.join(" · ", java.util.stream.Stream.of(date, event.getVenue(), event.getCircuit())
                .filter(s -> s != null && !s.isBlank()).toList());
        return new Chart(event.getName() + " Organization", subtitle,
                LocalDate.now().format(DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH)), sections);
    }

    // Slots run across each row: coordinator, program, rooming.
    private static int departmentSlot(String name) {
        String key = name.toLowerCase(Locale.ROOT).replace("&", "and")
                .replaceAll("[^a-z0-9]", "").replaceFirst("(department|dept)$", "");
        return switch (key) {
            case "accounts", "accounting" -> 0;
            case "audiovideo", "audiovisual", "av" -> 1;
            case "informationservices", "information" -> 2;
            case "attendant", "attendants" -> 3;
            case "baptism" -> 4;
            case "lostandfound", "lostfound" -> 5;
            case "firstaid" -> 6;
            case "technicalcrew", "techcrew" -> 7;
            case "roomingdesk", "rooming" -> 8;
            case "parking" -> 9;
            case "cleaning" -> 11;
            default -> -1;
        };
    }

    private static List<Cell> conventionLayout(List<Cell> departments) {
        var columns = List.of(new TreeMap<Integer, Cell>(), new TreeMap<Integer, Cell>(),
                new TreeMap<Integer, Cell>());
        var other = new ArrayList<Cell>();
        for (var cell : departments) {
            int slot = departmentSlot(cell.heading());
            if (slot < 0 || columns.get(slot % 3).putIfAbsent(slot, cell) != null) other.add(cell);
        }
        var result = new ArrayList<Cell>();
        var blank = new Cell("", List.of());
        while (columns.stream().anyMatch(column -> !column.isEmpty())) {
            for (var column : columns) result.add(column.isEmpty() ? blank : column.pollFirstEntry().getValue());
        }
        // Let Technical Crew occupy the empty program slot directly below it.
        for (int i = 1; i + 3 < result.size(); i += 3) {
            var cell = result.get(i);
            if (departmentSlot(cell.heading()) == 7 && result.get(i + 3) == blank) {
                result.set(i, new Cell(cell.heading(), cell.lines(), 2));
                result.remove(i + 3);
                break;
            }
        }
        result.addAll(other);
        return result;
    }

    private static Section positionSection(ChartPosition.Group group, Map<ChartPosition, List<String>> names) {
        var cells = group.positions().stream()
                .map(p -> new Cell(p.label, names.getOrDefault(p, List.of("Unassigned")).stream()
                        .map(name -> new Line("", name)).toList())).toList();
        return new Section(group.label, group == DUTIES ? 1 : 3, group != DUTIES, cells);
    }

    @Transactional
    public void save(long eventId, MultiValueMap<String, String> form) {
        var event = events.lockForVolunteerUpdate(eventId).orElseThrow(SchedulerService::notFound);
        if (event.getType() != Event.Type.REGIONAL_CONVENTION) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var members = new HashMap<String, Volunteer>();
        for (var v : participants(eventId)) members.put(v.getId().toString(), v);
        var chosen = new HashMap<Volunteer, Set<ChartPosition>>();
        for (var p : ChartPosition.values()) {
            var ids = form.getOrDefault(p.name(), List.of()).stream().filter(s -> !s.isBlank()).distinct().toList();
            if (!p.multiple() && ids.size() > 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            for (var id : ids) {
                var v = members.get(id);
                if (v == null || (p.group == COMMITTEE && !v.isCommittee()))
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose an eligible event participant.");
                chosen.computeIfAbsent(v, key -> EnumSet.noneOf(ChartPosition.class)).add(p);
            }
        }
        for (var v : members.values()) v.setChartPositions(chosen.getOrDefault(v, Set.of()));
        for (var d : departments.findByEventIdOrderByNameAscIdAsc(eventId)) {
            if (!form.containsKey("department_" + d.getId())) continue;
            d.setChartOverseer(override(form, "leader_" + d.getId(), members, false));
            d.setChartAssistants(override(form, "assistants_" + d.getId(), members, true));
        }
    }

    private static String override(MultiValueMap<String, String> form, String field,
                                   Map<String, Volunteer> members, boolean multiple) {
        if (!form.containsKey("override_" + field)) return null;
        var ids = form.getOrDefault(field, List.of()).stream().filter(s -> !s.isBlank()).distinct().toList();
        if ((!multiple && ids.size() > 1) || !members.keySet().containsAll(ids))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose eligible event participants.");
        return String.join(",", ids);
    }
}
