package org.volunteers.scheduler.controller;

import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import org.springframework.http.*;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.volunteers.scheduler.model.ChartPosition;
import org.volunteers.scheduler.model.Event;
import org.volunteers.scheduler.service.*;

@Controller
@RequestMapping("/events/{eventId}/directory")
public class OrganizationController {
    private final PhoneAccess access;
    private final OrganizationService organization;

    public OrganizationController(PhoneAccess access, OrganizationService organization) {
        this.access = access;
        this.organization = organization;
    }

    private Event authorize(long eventId, HttpSession session, boolean edit) {
        var scope = access.departmentAccess(session, eventId);
        var event = access.requestEvent(eventId);
        if (!scope.has("VIEW_PEOPLE") || !scope.has("VIEW_DEPARTMENTS") ||
                (edit && !scope.canEditOrganization(event)))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return event;
    }

    @GetMapping
    String directory(@PathVariable long eventId, @RequestParam(defaultValue = "false") boolean positions,
                     Model model, HttpSession session) {
        var event = authorize(eventId, session, positions);
        session.setAttribute("activeEvent", eventId);
        model.addAttribute("event", event);
        model.addAttribute("base", "/events/" + eventId);
        model.addAttribute("positions", positions);
        if (positions) {
            var candidates = organization.participants(eventId);
            model.addAttribute("candidates", candidates);
            model.addAttribute("chartDepartments", organization.chartDepartments(eventId, candidates));
            model.addAttribute("positionGroups", ChartPosition.Group.values());
        } else {
            model.addAttribute("chart", organization.chart(event));
            model.addAttribute("hasProgram", OrganizationPdf.programCover(event) != null);
        }
        return "pages/directory";
    }

    @PostMapping("/positions")
    String save(@PathVariable long eventId, @RequestParam MultiValueMap<String,String> form,
                HttpSession session, RedirectAttributes flash) {
        authorize(eventId, session, true);
        for (var position : ChartPosition.values())
            if (!position.multiple() && !form.containsKey(position.name()))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        organization.save(eventId, form);
        flash.addFlashAttribute("notice", "Organization chart updated.");
        return "redirect:/events/" + eventId + "/directory";
    }

    @GetMapping(value = "/organization.pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @ResponseBody
    ResponseEntity<byte[]> download(@PathVariable long eventId, HttpSession session,
                                    @RequestParam(defaultValue = "original") String format) throws IOException {
        var event = authorize(eventId, session, false);
        var chart = organization.chart(event);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("event-" + eventId + "-organization.pdf").build().toString())
                .body(new OrganizationPdf().render(chart, "program".equals(format) ? OrganizationPdf.programCover(event) : null));
    }
}
