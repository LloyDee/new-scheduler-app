package org.volunteers.scheduler;

import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.volunteers.scheduler.model.*;
import org.volunteers.scheduler.service.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:phone-tests;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
@Transactional
class PhoneLoginIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired SchedulerService service;
    @Autowired PhoneAccess access;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired org.volunteers.scheduler.bootstrap.PhoneLookupBackfill phoneBackfill;
    Event event;
    Department department;
    Volunteer volunteer;
    @BeforeEach void setup() {
        event = service.saveEvent(null, Map.of("type", "REGIONAL_CONVENTION", "startDate", "2027-06-04"));
        department = service.saveDepartment(event.getId(), null, Map.of("name", "Attendants"));
        var input = profile("2105550100"); input.put("departmentRole_" + department.getId(), "VOLUNTEER");
        volunteer = service.saveVolunteer(event.getId(), null, input);
    }
    Map<String,String> profile(String phone) {
        return new HashMap<>(Map.of("name", "Alex", "phone", phone, "email", "", "congregation", "Central", "privilege", "PUBLISHER"));
    }
    MockHttpSession session() {
        var session = new MockHttpSession(); session.setAttribute(PhoneAccess.SESSION, "2105550100");
        session.setAttribute("activeEvent", event.getId()); return session;
    }
    String base() { return "/events/" + event.getId(); }
    @Autowired BackupService backups;

    @Test void committeeStartsWithAdminAccessAndCanBeConfiguredIndependently() throws Exception {
        var owner = session();
        owner.setAttribute(PhoneAccess.SESSION, "8135160335");
        var member = profile("2105550100");
        member.put("eventAdministrator", "committee");
        member.put("id", volunteer.getId().toString());
        var save = post(base() + "/volunteers/save").session(owner).with(csrf());
        member.forEach(save::param);
        mvc.perform(save).andExpect(status().is3xxRedirection()).andExpect(flash().attributeExists("notice"));
        assertThat(volunteer.isCommittee()).isTrue();
        assertThat(volunteer.isEventAdministrator()).isFalse();
        assertThat(access.canCreateEvent(session())).isTrue();
        assertThat(access.canManage(session(), event.getId())).isTrue();
        assertThat(access.canAnnounce(session(), event.getId(), department.getId())).isTrue();
        mvc.perform(get(base() + "/directory").session(session())).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(">Convention Committee<")));
        mvc.perform(get(base() + "/volunteers?edit=" + volunteer.getId()).session(session())).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("value=\"committee\"")));
        mvc.perform(get(base() + "/directory/permission").session(session())).andExpect(status().isOk())
                .andExpect(model().attribute("canEditPermissions", true))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(">Convention Committee<")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("COMMITTEE.DELETE_EVENT")));
        event.updatePermissions("ADMIN.CREATE_SHIFT");
        var scope = access.departmentAccess(session(), event.getId());
        for (var permission : EventPermission.values())
            assertThat(scope.allows(permission)).as(permission.name())
                    .isEqualTo(scope.matrix().enabled(EventPermission.Column.ADMIN, permission));
        var checked = new HashSet<String>();
        for (var role : scope.matrix().columns()) for (var permission : EventPermission.values())
            if (permission.editable(role, true) && scope.matrix().enabled(role, permission)) checked.add(permission.key(role));
        checked.add("COMMITTEE.CREATE_SHIFT");
        checked.remove("COMMITTEE.DELETE_EVENT");
        access.savePermissions(owner, event.getId(), event.getPermissionRevision(), checked);
        assertThat(access.departmentAccess(session(), event.getId()).has("CREATE_SHIFT")).isTrue();
        assertThat(new EventPermission.Matrix(event).enabled(EventPermission.Column.ADMIN, EventPermission.CREATE_SHIFT)).isFalse();
        mvc.perform(post(base() + "/delete").session(session()).with(csrf())).andExpect(status().isForbidden());
    }

    @Test void committeeIsConventionOnlyAndSurvivesBackupRestore() throws Exception {
        var assembly = Map.of("type", "CIRCUIT_ASSEMBLY", "startDate", "2027-06-04", "assembly", "with Circuit Overseer");
        var other = service.saveEvent(null, assembly);
        var owner = session();
        owner.setAttribute(PhoneAccess.SESSION, "8135160335");
        String path = "/events/" + other.getId();
        for (String page : List.of("/directory/permission", "/volunteers?create=true"))
            mvc.perform(get(path + page).session(owner)).andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Committee"))));
        mvc.perform(post(path + "/directory/permission").session(owner).with(csrf())
                .param("revision", "0").param("enabled", "COMMITTEE.CREATE_SHIFT")).andExpect(status().isForbidden());
        var member = profile("2105550112");
        member.put("eventAdministrator", "committee");
        assertThatThrownBy(() -> service.saveVolunteer(other.getId(), null, member)).hasMessageContaining("Regional Convention");
        service.saveVolunteer(event.getId(), null, member);
        assertThatThrownBy(() -> service.saveEvent(event.getId(), assembly)).hasMessageContaining("Committee");
        var files = backups.capture(event.getId()).files();
        assertThatThrownBy(() -> backups.restore(other.getId(), files)).hasMessageContaining("Committee");
        backups.restore(event.getId(), files);
        assertThat(service.snapshot(event.getId()).volunteers()).filteredOn(Volunteer::isCommittee).hasSize(1);
    }
    @Test void ownerAlwaysHasAccessAndCanOverrideProtectedEventPermissions() throws Exception {
        String url = base() + "/directory/permission";
        var ownerSession = session();
        ownerSession.setAttribute(PhoneAccess.SESSION, "8135160335");
        var admin = profile("2105550111");
        admin.put("eventAdministrator","true");
        service.saveVolunteer(event.getId(), null, admin);
        var editor = session();
        editor.setAttribute(PhoneAccess.SESSION, "2105550111");
        var other = service.saveEvent(null, Map.of("type","REGIONAL_CONVENTION", "startDate","2028-06-04"));
        mvc.perform(post("/events/" + other.getId() + "/directory/permission").session(editor)
                .with(csrf()).param("revision","0")).andExpect(status().isForbidden());
        var form = mvc.perform(get(url).session(ownerSession)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var checked = java.util.regex.Pattern.compile("<input [^>]*name=\"enabled\"[^>]*>").matcher(form);
        var values = new HashSet<String>();
        while (checked.find()) {
            String tag = checked.group();
            if (!tag.contains("disabled") && tag.contains("checked"))
                values.add(tag.split("value=\"")[1].split("\"")[0]);
        }
        assertThat(values).doesNotContain("OWNER.CREATE_SHIFT").contains("ADMIN.CREATE_SHIFT", "CAPTAIN.CREATE_SHIFT", "ADMIN.PERMISSIONS");
        values.remove("ADMIN.CREATE_SHIFT");
        values.add("VOLUNTEER.CREATE_DEPT");
        values.add("CAPTAIN.DELETE_DEPT");
        mvc.perform(post(url).session(ownerSession).with(csrf()).param("revision","0")
                .param("enabled", values.toArray(String[]::new))).andExpect(status().is3xxRedirection());
        mvc.perform(get(base() + "/departments?create=true").session(session())).andExpect(status().isOk());
        values.removeIf(key -> {
            var parts = key.split("\\.");
            return !EventPermission.valueOf(parts[1]).editable(EventPermission.Column.valueOf(parts[0]), false);
        });
        mvc.perform(post(url).session(editor).with(csrf()).param("revision","1")
                .param("enabled", values.toArray(String[]::new))).andExpect(status().is3xxRedirection());
        mvc.perform(get(base() + "/schedule?create=true").session(ownerSession)).andExpect(status().isOk());
        var captain = profile("2105550112");
        captain.put("departmentRole_" + department.getId(), "CAPTAIN");
        service.saveVolunteer(event.getId(), null, captain);
        var captainSession = session();
        captainSession.setAttribute(PhoneAccess.SESSION, "2105550112");
        var parking = service.saveDepartment(event.getId(), null, Map.of("name", "Parking"));
        mvc.perform(post(base() + "/departments/" + parking.getId() + "/delete").session(captainSession).with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertThat(service.snapshot(event.getId()).departments()).extracting(Department::getId).doesNotContain(parking.getId());
        mvc.perform(post(base() + "/schedule/save").session(editor).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(get(base() + "/departments?create=true").session(session())).andExpect(status().isOk());
        mvc.perform(get("/events/" + other.getId() + "/schedule?create=true").session(ownerSession))
                .andExpect(status().isOk());
    }
    @Test void permissionTabIsReadOnlyForVolunteersAndScopedToEvent() throws Exception {
        String url = base() + "/directory/permission";
        var visitor = session();
        var html = mvc.perform(get(url).session(visitor)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("Read only", "VOLUNTEER.CREATE_SHIFT").doesNotContain("Save changes");
        mvc.perform(post(url).session(visitor).with(csrf()).param("revision","0")).andExpect(status().isForbidden());
        var admin = profile("2105550111");
        admin.put("eventAdministrator","true");
        service.saveVolunteer(event.getId(), null, admin);
        var editor = session();
        editor.setAttribute(PhoneAccess.SESSION, "2105550111");
        mvc.perform(get(url).session(editor)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Save changes")));
        mvc.perform(post(url).session(editor).with(csrf()).param("revision","0").param("enabled","OWNER.CREATE_SHIFT"))
                .andExpect(status().isForbidden());
        mvc.perform(get(base() + "/schedule?create=true").session(visitor)).andExpect(status().isForbidden());
        mvc.perform(post(url).session(editor).with(csrf()).param("revision","0").param("enabled","VOLUNTEER.CREATE_SHIFT"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get(base() + "/schedule?create=true").session(visitor)).andExpect(status().isOk());
        mvc.perform(get(base() + "/reports").session(visitor)).andExpect(status().isForbidden());
        mvc.perform(post(url).session(editor).with(csrf()).param("revision","0")).andExpect(status().isConflict());
    }
    @Test void captainCannotTransferLeadershipByEditingLoginPhone() throws Exception {
        var input = profile("2105550100");
        input.put("departmentRole_" + department.getId(), "CAPTAIN");
        service.saveVolunteer(event.getId(), volunteer.getId(), input);
        var leader = profile("2105550101");
        leader.put("departmentRole_" + department.getId(), "OVERSEER");
        var target = service.saveVolunteer(event.getId(), null, leader);
        String editor = mvc.perform(get(base() + "/volunteers?edit=" + target.getId()).session(session()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(editor).contains("Overseer (read only)", "readonly");
        mvc.perform(post(base() + "/volunteers/save").session(session()).with(csrf())
                .param("id", target.getId().toString()).param("name", "Sam").param("phone", "2105550102")
                .param("privilege", "PUBLISHER").param("congregation", "Central"))
                .andExpect(status().isForbidden());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"OVERSEER", "ASSISTANT_OVERSEER", "CAPTAIN"})
    void departmentManagerLimits(String role) throws Exception {
        var other = service.saveDepartment(event.getId(), null, Map.of("name", "Parking"));
        var input = profile("2105550100");
        input.put("departmentRole_" + department.getId(), role);
        service.saveVolunteer(event.getId(), volunteer.getId(), input);
        mvc.perform(get("/events").session(session())).andExpect(model().attribute("canCreateEvent", false));
        mvc.perform(get("/events?create=true").session(session())).andExpect(status().isForbidden());
        mvc.perform(post("/events/save").session(session()).with(csrf())).andExpect(status().isForbidden());
        String path = base() + "/departments";
        mvc.perform(get(path + "?edit=" + department.getId()).session(session())).andExpect(status().isOk());
        mvc.perform(post(path + "/save").session(session()).with(csrf())
                .param("id", department.getId().toString()).param("name", "Welcome")).andExpect(status().is3xxRedirection());
        mvc.perform(post(path + "/" + other.getId() + "/delete").session(session()).with(csrf()))
                .andExpect(status().isForbidden());
        if (!role.equals("CAPTAIN")) {
            mvc.perform(get(path + "?edit=" + other.getId()).session(session())).andExpect(status().isForbidden());
            mvc.perform(post(path + "/save").session(session()).with(csrf())
                    .param("id", other.getId().toString()).param("name", "Changed")).andExpect(status().isForbidden());
            mvc.perform(post(path + "/save").session(session()).with(csrf()).param("name", "New"))
                    .andExpect(status().isForbidden());
            return;
        }
        mvc.perform(post(path + "/" + department.getId() + "/delete").session(session()).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post(path + "/save").session(session()).with(csrf()).param("id", department.getId().toString())
                .param("leadershipSubmitted", "true").param("overseerId", volunteer.getId().toString()))
                .andExpect(status().isForbidden());
        String editor = mvc.perform(get(base() + "/volunteers?create=true").session(session()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(editor).contains("value=\"CAPTAIN\"").doesNotContain("value=\"OVERSEER\"", "value=\"ASSISTANT_OVERSEER\"");
        for (String higher : List.of("OVERSEER", "ASSISTANT_OVERSEER", "ADMIN")) {
            mvc.perform(post(base() + "/volunteers/save").session(session()).with(csrf())
                    .param("name", "Sam").param("phone", "2105550101").param("congregation", "Central")
                    .param("privilege", "PUBLISHER").param("departmentRole_" + department.getId(), higher))
                    .andExpect(status().isForbidden());
        }
        var csv = "Name,Phone,Email,Congregation,Privilege,Notes,Department: Parking\r\nSam,2105550101,,Central,Publisher,,Overseer\r\n";
        var file = new org.springframework.mock.web.MockMultipartFile("file", "roles.csv", "text/csv", csv.getBytes());
        mvc.perform(multipart("/settings/data/volunteers/import").file(file).session(session()).with(csrf()))
                .andExpect(status().isForbidden());
    }
    @Test void organizationEditingRequiresOwnerOrCommitteeForThisConvention() throws Exception {
        String path = base() + "/directory";
        var admin = profile("2105550100");
        admin.put("eventAdministrator", "true");
        service.saveVolunteer(event.getId(), volunteer.getId(), admin);
        var other = service.saveEvent(null, Map.of("type", "REGIONAL_CONVENTION", "startDate", "2028-06-04"));
        admin.put("eventAdministrator", "committee");
        service.saveVolunteer(other.getId(), null, admin);
        mvc.perform(get(path).session(session())).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Edit Organization"))));
        mvc.perform(get(path + "?positions=true").session(session())).andExpect(status().isForbidden());
        mvc.perform(post(path + "/positions").session(session()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get(path + "/organization.pdf").session(session())).andExpect(status().isOk());

        String permitted = "/events/" + other.getId() + "/directory";
        other.updatePermissions("COMMITTEE,COMMITTEE.ADMINISTER");
        mvc.perform(get(permitted).session(session())).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Edit Organization")));
        mvc.perform(get(permitted + "?positions=true").session(session())).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<h2>Edit Organization</h2>")));
        var save = post(permitted + "/positions").session(session()).with(csrf());
        for (var p : ChartPosition.values()) save.param(p.name(), "");
        mvc.perform(save).andExpect(redirectedUrl(permitted));
    }

    @Test void chartRolesAndLandscapePdfUseTheSameEventData() throws Exception {
        var owner = session();
        owner.setAttribute(PhoneAccess.SESSION, "8135160335");
        var leader = profile("2105550150");
        leader.put("name", "José Rivera");
        leader.put("eventAdministrator", "committee");
        leader.put("departmentRole_" + department.getId(), "OVERSEER");
        var member = service.saveVolunteer(event.getId(), null, leader);
        String path = base() + "/directory";
        mvc.perform(get(path).session(session())).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Committee members"))));
        mvc.perform(get(path + "?positions=true").session(session())).andExpect(status().isForbidden());
        mvc.perform(post(path + "/positions").session(session()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get(path + "?positions=true").session(owner)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<legend>Department Overseers and Assistants</legend>")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Save positions")));
        var save = post(path + "/positions").session(owner).with(csrf())
                .param("department_" + department.getId(), "1")
                .param("override_leader_" + department.getId(), "on")
                .param("leader_" + department.getId(), volunteer.getId().toString())
                .param("override_assistants_" + department.getId(), "on")
                .param("assistants_" + department.getId(), member.getId().toString());
        for (var p : ChartPosition.values()) save.param(p.name(), switch (p) {
            case COORDINATOR -> member.getId().toString();
            case PROGRAM_ASSISTANT, AUDITOR -> volunteer.getId().toString();
            default -> "";
        });
        for (String duty : java.util.List.of("AUDITOR", "SAFETY", "CHAIRMAN_ASSISTANT"))
            save.param(duty, member.getId().toString(), volunteer.getId().toString());
        mvc.perform(save).andExpect(status().is3xxRedirection());
        assertThat(member.getDepartmentRoles().get(department)).isEqualTo(Volunteer.Role.OVERSEER);
        assertThat(access.canManage(session(), event.getId())).isFalse();
        var html = mvc.perform(get(path).session(session())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(html).contains("José Rivera", "Alex", "Accounts Auditor", "organization.pdf")
                .contains("<strong>Overseer:</strong> Alex", "<strong>Assistant:</strong> José Rivera")
                .containsSubsequence("Committee Assistants", "Department Overseers and Assistants", "Attendants", "Additional responsibilities")
                .doesNotContain("(Central)", "2105550150", "Edit Organization", "Safety Coordinator’s Assistant");
        var pdf = mvc.perform(get(path + "/organization.pdf").session(session()))
                .andExpect(status().isOk()).andExpect(content().contentType("application/pdf"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("attachment")))
                .andReturn().getResponse().getContentAsByteArray();
        var reader = new com.lowagie.text.pdf.PdfReader(pdf);
        assertThat(reader.getNumberOfPages()).isOne();
        assertThat(reader.getPageSizeWithRotation(1).getWidth()).isGreaterThan(reader.getPageSizeWithRotation(1).getHeight());
        String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
        assertThat(text).contains("José Rivera", "Alex", "ATTENDANTS", "ACCOUNTS AUDITOR").doesNotContain("(Central)", "2105550150");
        reader.close();
        var files = backups.capture(event.getId()).files();
        backups.restore(event.getId(), files);
        assertThat(service.snapshot(event.getId()).volunteers()).anyMatch(v -> v.getChartPositions().contains(ChartPosition.COORDINATOR));
        var restored = service.snapshot(event.getId()).departments().getFirst();
        mvc.perform(get(path).session(owner)).andExpect(content().string(org.hamcrest.Matchers.containsString("<strong>Overseer:</strong> Alex")));
        var reset = post(path + "/positions").session(owner).with(csrf()).param("department_" + restored.getId(), "1");
        for (var p : ChartPosition.values()) reset.param(p.name(), "");
        mvc.perform(reset).andExpect(status().is3xxRedirection());
        mvc.perform(get(path).session(owner)).andExpect(content().string(org.hamcrest.Matchers.containsString("<strong>Overseer:</strong> José Rivera")));
        var people = service.snapshot(event.getId()).volunteers();
        mvc.perform(reset.param("CHAIRMAN", people.getFirst().getId().toString(), people.getLast().getId().toString()))
                .andExpect(status().isBadRequest());
    }

    @Autowired OrganizationService organization;

    @Test void conventionDepartmentsStayUnderTheirCommitteeOfficers() {
        for (String name : List.of("Cleaning", "Technical Crew", "Lost & Found", "Parking", "Baptism",
                "First Aid", "Information Services", "Rooming Desk", "Audio-Video Department", "Accounts", "Custom"))
            service.saveDepartment(event.getId(), null, Map.of("name", name));
        var sections = organization.chart(event).sections();
        var cells = sections.get(2).cells();
        assertThat(cells.get(7).rowSpan()).isEqualTo(2);
        assertThat(sections.get(3).columns()).isOne();
        assertThat(sections.get(3).cells()).hasSize(4);
        assertThat(cells).extracting(OrganizationService.Cell::heading).containsExactly(
                "Accounts", "Audio-Video Department", "Information Services",
                "Attendants", "Baptism", "Lost & Found",
                "First Aid", "Technical Crew", "Rooming Desk",
                "Parking", "Cleaning", "Custom");
    }

    @Test void assemblyChartPaginatesAndRequiresBothReadPermissions() throws Exception {
        var assembly = service.saveEvent(null, Map.of("type", "CIRCUIT_ASSEMBLY", "startDate", "2027-06-04",
                "assembly", "with Circuit Overseer", "circuit", "FL-58A"));
        for (int i = 1; i <= 75; i++) service.saveDepartment(assembly.getId(), null, Map.of("name", "Team " + (100 + i)));
        String path = "/events/" + assembly.getId() + "/directory";
        String directory = mvc.perform(get(path).session(session())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(directory).contains("data-app-dialog=\"pdf-format\"", "Choose a PDF format",
                "organization.pdf?format=original", "organization.pdf?format=program");
        var pdf = mvc.perform(get(path + "/organization.pdf").session(session())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        var reader = new com.lowagie.text.pdf.PdfReader(pdf);
        assertThat(reader.getNumberOfPages()).isGreaterThan(1);
        var extractor = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader);
        assertThat(extractor.getTextFromPage(1)).contains("TEAM 101", "FL-58A").doesNotContain("COMMITTEE");
        assertThat(extractor.getTextFromPage(reader.getNumberOfPages())).contains("TEAM 175");
        reader.close();
        var program = mvc.perform(get(path + "/organization.pdf").param("format", "program").session(session()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(program, java.nio.charset.StandardCharsets.ISO_8859_1)).contains("/Subtype/Image");
        assertThat(new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("/Subtype/Image");
        for (String right : List.of("VIEW_PEOPLE", "VIEW_DEPARTMENTS")) {
            assembly.updatePermissions("VOLUNTEER." + right);
            mvc.perform(get(path).session(session())).andExpect(status().isForbidden());
            mvc.perform(get(path + "/organization.pdf").session(session())).andExpect(status().isForbidden());
        }
    }

    @Test void organizationListsOnlyActiveLeadersOfCurrentEvent() throws Exception {
        var leader = profile("2105550100");
        leader.put("departmentRole_" + department.getId(), "OVERSEER");
        service.saveVolunteer(event.getId(), volunteer.getId(), leader);
        var other = service.saveEvent(null, Map.of("type", "REGIONAL_CONVENTION", "startDate", "2028-06-04"));
        var input = profile("2105550101");
        input.put("name", "Other Participant");
        input.put("departmentChoice", "none");
        service.saveVolunteer(other.getId(), null, input);
        var owner = profile("2105550102");
        owner.put("name", "Legacy Owner");
        owner.put("departmentChoice", "none");
        service.saveVolunteer(event.getId(), null, owner).setPhone("8135160335");
        var session = session();
        session.setAttribute("activeEvent", other.getId());
        String html = mvc.perform(get(base() + "/directory").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("Alex", "Attendants", "Overseer", ">Organization<", "Download PDF")
                .contains("organization.pdf\">Download PDF</a>")
                .doesNotContain("<h1>Directory</h1>", "pdf-format", "Central", "Other Participant", "Legacy Owner", "2105550100");
        assertThat(session.getAttribute("activeEvent")).isEqualTo(event.getId());
    }
    @Test void greetingUsesOnlyFirstNameBesideLogout() throws Exception {
        var input = profile("2105550100");
        input.put("name", "Lloyd Jayson Pintac");
        input.put("departmentRole_" + department.getId(), "VOLUNTEER");
        service.saveVolunteer(event.getId(), volunteer.getId(), input);
        mvc.perform(get("/events").session(session())).andExpect(status().isOk())
            .andExpect(model().attribute("currentUserFirstName", "Lloyd"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(">Hi Lloyd</a>")));
    }
    @Test void greetingLinksAcrossTabsAndSectionResponses() throws Exception {
        for (String path : List.of(base() + "/home", base() + "/volunteers", base() + "/departments",
                base() + "/schedule", base() + "/reports", base() + "/more", "/settings", "/events")) {
            for (boolean section : List.of(false, true)) {
                var request = get(path).session(session());
                if (section) request.header("X-Scheduler-Section", "main");
                mvc.perform(request).andExpect(status().isOk())
                    .andExpect(model().attribute("currentVolunteerId", volunteer.getId()))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("data-own-volunteer-link")))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString(path.endsWith("/volunteers")
                        ? "revealSelf=true#volunteer-name-" + volunteer.getId()
                        : base() + "/volunteers?view=" + volunteer.getId())));
            }
        }
        var noEvent = session(); noEvent.removeAttribute("activeEvent");
        mvc.perform(get("/settings").session(noEvent)).andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("data-own-volunteer-link"))));
    }
    @Test void greetingLinksToOwnEventCardEvenWhenSearchAndDepartmentHideIt() throws Exception {
        var otherDepartment = service.saveDepartment(event.getId(), null, Map.of("name", "Parking"));
        mvc.perform(get(base() + "/volunteers").session(session()).param("q", "no-match")
                .param("departmentId", otherDepartment.getId().toString()).param("page", "5"))
            .andExpect(status().isOk()).andExpect(model().attribute("currentVolunteerId", volunteer.getId()))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("revealSelf=true#volunteer-name-" + volunteer.getId())))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("data-own-volunteer-link")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("data-volunteer-search")));
        mvc.perform(get(base() + "/volunteers").session(session()).param("view", volunteer.getId().toString())
                .param("q", "no-match").param("departmentId", otherDepartment.getId().toString()))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("data-open-on-load=\"true\"")));
        var other = service.saveEvent(null, Map.of("type", "REGIONAL_CONVENTION", "startDate", "2027-07-02"));
        mvc.perform(get("/events/" + other.getId() + "/volunteers").session(session()))
            .andExpect(status().isOk()).andExpect(model().attributeDoesNotExist("currentVolunteerId"))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("data-own-volunteer-link"))));
    }
    @Test void revealSelfPreservesFiltersAndPageWithoutOpeningDialog() throws Exception {
        var otherDepartment = service.saveDepartment(event.getId(), null, Map.of("name", "Parking"));
        mvc.perform(get(base() + "/volunteers").session(session()).param("q", "no-match")
                .param("departmentId", otherDepartment.getId().toString()).param("page", "5").param("revealSelf", "true"))
            .andExpect(status().isOk()).andExpect(model().attribute("revealedVolunteerId", volunteer.getId()))
            .andExpect(model().attribute("q", "no-match"))
            .andExpect(model().attribute("departmentId", otherDepartment.getId()))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("page=5")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"volunteer-name-" + volunteer.getId() + "\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("shown in addition to the current results")))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("data-open-on-load=\"true\""))));
        mvc.perform(get(base() + "/volunteers").session(session()).param("revealSelf", "true"))
            .andExpect(status().isOk()).andExpect(model().attributeDoesNotExist("revealedVolunteerId"));
    }
    @Test void existingPhoneRecordsAreBackfilledAndEditsUpdateLookup() {
        jdbc.update("update volunteer set normalized_phone = null where id = ?", volunteer.getId());
        phoneBackfill.run(null);
        phoneBackfill.run(null);
        assertThat(access.matching("+1 (210) 555-0100")).extracting(Volunteer::getId).contains(volunteer.getId());
        var edited = profile("2105550102");
        edited.put("departmentRole_" + department.getId(), "VOLUNTEER");
        service.saveVolunteer(event.getId(), volunteer.getId(), edited);
        assertThat(access.matching("2105550100")).isEmpty();
        assertThat(access.matching("2105550102")).extracting(Volunteer::getId).contains(volunteer.getId());
    }
    @Test void searchFindsVolunteersBeyondFirstPageAcrossAllSearchFields() throws Exception {
        for (int i = 0; i < 26; i++) {
            var input = profile("21055502" + String.format("%02d", i));
            input.put("name", "Before " + i);
            input.put("departmentChoice", "none");
            service.saveVolunteer(event.getId(), null, input);
        }
        var target = profile("2105550999");
        target.put("name", "Zulu Person");
        target.put("departmentChoice", "none");
        target.put("congregation", "Unique Congregation");
        target.put("email", "unique@example.com");
        var record = service.saveVolunteer(event.getId(), null, target);
        assertThat(service.volunteerPage(event.getId(), null, "", 0, List.of()).page().getContent())
            .extracting(Volunteer::getId).doesNotContain(record.getId());
        for (String query : List.of("zULu", "Unique Congregation", "555-0999", "unique@example.com")) {
            mvc.perform(get(base() + "/volunteers").session(session()).param("departmentId", "").param("q", query))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("1 volunteers")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Zulu Person")));
        }
    }
    @Test void anonymousMustLoginAndPublicFormsRender() throws Exception {
        mvc.perform(get("/events")).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/login")).andExpect(status().isOk());
        mvc.perform(get("/signup")).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Add a volunteer")));
    }
    @Test void normalizedGlobalLoginAndUnknownNumber() throws Exception {
        mvc.perform(post("/login").with(csrf()).param("phone", "+1 (210) 555-0100"))
            .andExpect(redirectedUrl("/events")).andExpect(request().sessionAttribute(PhoneAccess.SESSION, "2105550100"));
        mvc.perform(post("/login").with(csrf()).param("phone", "2105550199"))
            .andExpect(redirectedUrl("/login")).andExpect(flash().attribute("error", "Phone number not found. Please sign up."));
    }
    @Test void signupEventChoicesShowCircuitAndVenueAndRestoreSelection() throws Exception {
        Event assembly = service.saveEvent(null, Map.of("type", "CIRCUIT_ASSEMBLY",
                "assembly", "with Circuit Overseer", "startDate", "2027-06-05",
                "circuit", "FL-58B", "venue", "Assembly Hall " + "LongVenue".repeat(20)));
        event.setCircuit("LEGACY-CIRCUIT");
        event.setVenue("Convention Center");
        mvc.perform(get("/signup"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<strong>" + assembly.getName() + "</strong>")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Circuit: <span>FL-58B</span>")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Venue: <span>" + assembly.getVenue() + "</span>")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Venue: <span>Convention Center</span>")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("LEGACY-CIRCUIT"))))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("type=\"radio\" name=\"eventId\" required")));
        var result = mvc.perform(post("/signup").with(csrf())
                .param("eventId", assembly.getId().toString()).param("name", ""))
                .andExpect(redirectedUrl("/signup")).andReturn();
        mvc.perform(get("/signup").flashAttrs(result.getFlashMap()))
                .andExpect(content().string(org.hamcrest.Matchers.matchesPattern("(?s).*<input[^>]*name=\"eventId\"[^>]*value=\"" + assembly.getId() + "\"[^>]*checked=\"checked\"[^>]*>.*")));
        event.setVenue("");
        mvc.perform(get("/signup"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Convention Center"))));
    }

    @Test void signupRejectsGlobalDuplicateAndCannotGrantRoles() {
        Event other = service.saveEvent(null, Map.of("type", "REGIONAL_CONVENTION", "startDate", "2027-06-11"));
        assertThatThrownBy(() -> access.signup(other.getId(), profile("+1 (210) 555-0100")))
            .hasMessageContaining("already exists");
        var input = profile("2105550101"); input.put("departmentRole_" + department.getId(), "ADMIN"); input.put("eventAdministrator", "true");
        Volunteer created = access.signup(event.getId(), input);
        assertThat(created.getDepartmentRoles()).isEmpty();
        assertThat(created.isEventAdministrator()).isFalse();
    }
    @Test void volunteerCanEditOnlySelfAndCannotPromoteSelf() throws Exception {
        mvc.perform(post(base() + "/volunteers/save").session(session()).with(csrf())
            .param("id", volunteer.getId().toString()).param("name", "Updated").param("phone", "2105550100")
            .param("congregation", "Central").param("departmentRole_" + department.getId(), "ADMIN"))
            .andExpect(status().is3xxRedirection());
        assertThat(service.volunteer(event.getId(), volunteer.getId()).getName()).isEqualTo("Updated");
        assertThat(access.canManage(session(), event.getId())).isFalse();
        mvc.perform(post(base() + "/volunteers/save").session(session()).with(csrf()).param("id", "999999"))
            .andExpect(status().isForbidden());
        mvc.perform(get(base() + "/volunteers").session(session()).param("edit", volunteer.getId().toString()))
            .andExpect(status().isOk());
    }
    @Test void managementPostsAndEditorUrlsAreDenied() throws Exception {
        for (String path : List.of("/volunteers/save", "/departments/save", "/schedule/save", "/schedule/1/assignments",
                "/schedule/1/assign", "/schedule/1/assign-batch", "/backups/restore", "/volunteers/1/delete")) {
            mvc.perform(post(base() + path).session(session()).with(csrf())).andExpect(status().isForbidden());
        }
        for (String path : List.of("/settings/data/volunteers/import", base() + "/announcements/broadcast", "/events/save"))
            mvc.perform(post(path).session(session()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get(base() + "/schedule").session(session()).param("create", "true")).andExpect(status().isForbidden());
    }
    @Test void departmentManagementRolesAreAllowedOnlyInTheirEvent() {
        Event other = service.saveEvent(null, Map.of("type", "REGIONAL_CONVENTION", "startDate", "2027-06-11"));
        for (Volunteer.Role role : Volunteer.Role.values()) {
            if (role == Volunteer.Role.ADMIN) continue; // Admin is now an event permission.
            var input = profile("2105550100"); input.put("departmentRole_" + department.getId(), role.name());
            service.saveVolunteer(event.getId(), volunteer.getId(), input);
            assertThat(access.canManage(session(), event.getId())).isEqualTo(Set.of(Volunteer.Role.ADMIN,
                Volunteer.Role.OVERSEER, Volunteer.Role.ASSISTANT_OVERSEER, Volunteer.Role.CAPTAIN).contains(role));
            assertThat(access.canManage(session(), other.getId())).isFalse();
        }
    }
    @Test void departmentDefaultsCanBeClearedAndPagesRender() throws Exception {
        for (String page : List.of("/volunteers", "/schedule")) {
            mvc.perform(get(base() + page).session(session())).andExpect(status().isOk())
                .andExpect(model().attribute("departmentId", department.getId()));
            mvc.perform(get(base() + page).session(session()).param("departmentId", ""))
                .andExpect(status().isOk()).andExpect(model().attribute("departmentId", org.hamcrest.Matchers.nullValue()));
        }
        for (String page : List.of("/home", "/departments", "/reports", "/more"))
            mvc.perform(get(base() + page).session(session())).andExpect(status().isOk());
        mvc.perform(get("/events").session(session())).andExpect(status().isOk());
        mvc.perform(get("/settings").session(session())).andExpect(status().isOk());
    }
    @Test void scheduleDefaultsToOwnDepartmentAndRoleAppropriateViewAcrossAllDays() throws Exception {
        var first = service.saveShift(event.getId(), null, Map.of("name", "Friday welcome", "departmentId", department.getId().toString(),
            "date", "2027-06-04", "startTime", "09:00", "endTime", "10:00", "requiredCount", "2"));
        var second = service.saveShift(event.getId(), null, Map.of("name", "Saturday welcome", "departmentId", department.getId().toString(),
            "date", "2027-06-05", "startTime", "09:00", "endTime", "10:00", "requiredCount", "2"));
        service.saveShift(event.getId(), null, Map.of("name", "Unassigned welcome", "departmentId", department.getId().toString(),
            "date", "2027-06-04", "startTime", "11:00", "endTime", "12:00", "requiredCount", "2"));
        service.assign(event.getId(), first.getId(), volunteer.getId(), false);
        service.assign(event.getId(), second.getId(), volunteer.getId(), false);
        mvc.perform(get(base() + "/schedule").session(session())).andExpect(status().isOk())
            .andExpect(model().attribute("departmentId", department.getId()))
            .andExpect(model().attribute("scheduleView", "mine"))
            .andExpect(model().attribute("date", org.hamcrest.Matchers.nullValue()))
            .andExpect(model().attribute("rows", org.hamcrest.Matchers.hasSize(2)));
        for (Volunteer.Role role : List.of(Volunteer.Role.OVERSEER, Volunteer.Role.ASSISTANT_OVERSEER)) {
            var input = profile("2105550100");
            input.put("departmentRole_" + department.getId(), role.name());
            service.saveVolunteer(event.getId(), volunteer.getId(), input);
            mvc.perform(get(base() + "/schedule").session(session())).andExpect(status().isOk())
                .andExpect(model().attribute("departmentId", department.getId()))
                .andExpect(model().attribute("scheduleView", "all"))
                .andExpect(model().attribute("date", org.hamcrest.Matchers.nullValue()))
                .andExpect(model().attribute("rows", org.hamcrest.Matchers.hasSize(3)));
        }
        mvc.perform(get(base() + "/schedule").session(session()).param("departmentId", "").param("view", "mine").param("date", "2027-06-05"))
            .andExpect(status().isOk())
            .andExpect(model().attribute("departmentId", org.hamcrest.Matchers.nullValue()))
            .andExpect(model().attribute("scheduleView", "mine"))
            .andExpect(model().attribute("rows", org.hamcrest.Matchers.hasSize(1)));
    }
    @Test void homeWithoutAssignmentsShowsPersonalEmptyState() throws Exception {
        mvc.perform(get(base() + "/home").session(session())).andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("No upcoming assignments")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("href=\"" + base() + "/schedule?view=all\"")))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Create a shift or adjust your filters"))));
        mvc.perform(get(base() + "/schedule").session(session()).param("view", "all"))
            .andExpect(status().isOk())
            .andExpect(model().attribute("departmentId", department.getId()))
            .andExpect(model().attribute("scheduleView", "all"));
    }
    @Test void personalShiftsAndHighlightUseIdentityNotName() throws Exception {
        var shift = service.saveShift(event.getId(), null, Map.of("name", "Welcome", "departmentId", department.getId().toString(),
            "date", "2027-06-04", "startTime", "09:00", "endTime", "10:00", "requiredCount", "2"));
        service.assign(event.getId(), shift.getId(), volunteer.getId(), false);
        var otherInput = profile("2105550101");
        otherInput.put("departmentRole_" + department.getId(), "VOLUNTEER");
        var sameName = service.saveVolunteer(event.getId(), null, otherInput);
        assertThat(sameName.getName()).isEqualTo(volunteer.getName());
        var otherShift = service.saveShift(event.getId(), null, Map.of("name", "Other welcome", "departmentId", department.getId().toString(),
            "date", "2027-06-04", "startTime", "10:00", "endTime", "11:00", "requiredCount", "2"));
        service.assign(event.getId(), otherShift.getId(), sameName.getId(), false);
        mvc.perform(get(base() + "/home").session(session())).andExpect(status().isOk())
            .andExpect(model().attribute("upcoming", org.hamcrest.Matchers.hasSize(1)))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Your next shift")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Contact person")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("No contact assigned")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"shift-" + shift.getId() + "\"")))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("id=\"shift-" + otherShift.getId() + "\""))));
        String html = mvc.perform(get(base() + "/schedule").session(session()).param("view", "all"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String ownCard = html.substring(html.indexOf("id=\"shift-" + shift.getId() + "\""));
        ownCard = ownCard.substring(0, ownCard.indexOf("</article>"));
        assertThat(ownCard).contains("assigned-person is-you", "class=\"you-badge\">You</small>");
        String otherCard = html.substring(html.indexOf("id=\"shift-" + otherShift.getId() + "\""));
        otherCard = otherCard.substring(0, otherCard.indexOf("</article>"));
        assertThat(otherCard).contains("assigned-person", sameName.getName()).doesNotContain("is-you", "you-badge");

        var overseer = profile("2105550102");
        overseer.put("name", "Jordan Contact");
        overseer.put("departmentRole_" + department.getId(), "OVERSEER");
        service.saveVolunteer(event.getId(), null, overseer);
        mvc.perform(get(base() + "/home").session(session())).andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Jordan Contact")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Department overseer")));
    }
    @Test void logoutEndsSessionAndCsrfIsRequired() throws Exception {
        mvc.perform(post("/login").param("phone", "2105550100")).andExpect(status().isForbidden());
        var session = session();
        mvc.perform(post("/logout").session(session).with(csrf())).andExpect(redirectedUrl("/login"));
        assertThat(session.isInvalid()).isTrue();
    }
}
