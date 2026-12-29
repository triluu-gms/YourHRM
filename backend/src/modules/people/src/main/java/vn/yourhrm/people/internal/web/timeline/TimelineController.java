package vn.yourhrm.people.internal.web.timeline;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.timeline.TimelineService;
import vn.yourhrm.people.internal.application.timeline.TimelineService.Entry;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Dev1 ppl-p2, BR-PPL-006: the employee timeline, newest first, filtered by category and effective-date range. */
@Baseline("baseline.people.master")
@RestController
@RequestMapping("/api/v1/people")
class TimelineController {

    private final TimelineService timeline;

    TimelineController(TimelineService timeline) {
        this.timeline = timeline;
    }

    @GetMapping("/employments/{id}/timeline")
    @RequiresPermission(PeoplePermissions.TIMELINE_VIEW)
    public List<Entry> ofEmployment(@PathVariable UUID id, @RequestParam(required = false) Set<String> category,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return timeline.ofEmployment(id, category, from, to);
    }

    @GetMapping("/persons/{id}/timeline")
    @RequiresPermission(PeoplePermissions.TIMELINE_VIEW)
    public List<Entry> ofPerson(@PathVariable UUID id, @RequestParam(required = false) Set<String> category,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return timeline.ofPerson(id, category, from, to);
    }
}
