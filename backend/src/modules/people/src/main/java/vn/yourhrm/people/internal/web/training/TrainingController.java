package vn.yourhrm.people.internal.web.training;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.training.TrainingService;
import vn.yourhrm.people.internal.application.training.TrainingService.AttendanceLine;
import vn.yourhrm.people.internal.application.training.TrainingService.Completed;
import vn.yourhrm.people.internal.application.training.TrainingService.CourseInput;
import vn.yourhrm.people.internal.application.training.TrainingService.CourseView;
import vn.yourhrm.people.internal.application.training.TrainingService.EnrolmentView;
import vn.yourhrm.people.internal.application.training.TrainingService.ResultLine;
import vn.yourhrm.people.internal.application.training.TrainingService.SessionInput;
import vn.yourhrm.people.internal.application.training.TrainingService.SessionView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Training courses, classes, enrolments, attendance and results (BR-PPL-100). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class TrainingController {

    record StatusRequest(String status, Integer version) {
    }

    record VersionRequest(Integer version) {
    }

    record NominateRequest(List<UUID> employmentIds) {
    }

    private final TrainingService training;

    TrainingController(TrainingService training) {
        this.training = training;
    }

    @GetMapping("/training-courses")
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public List<CourseView> courses(@RequestParam(required = false) Boolean activeOnly) {
        return training.courses(activeOnly);
    }

    @PostMapping("/training-courses")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public CourseView createCourse(@RequestBody CourseInput in) {
        return training.createCourse(in);
    }

    @PutMapping("/training-courses/{id}")
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public CourseView updateCourse(@PathVariable UUID id, @RequestBody CourseInput in) {
        return training.updateCourse(id, in);
    }

    @GetMapping("/training-sessions")
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public List<SessionView> sessions(@RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return training.sessions(status, from, to);
    }

    @GetMapping("/training-sessions/{id}")
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public SessionView session(@PathVariable UUID id) {
        return training.session(id);
    }

    @PostMapping("/training-sessions")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public SessionView createSession(@RequestBody SessionInput in) {
        return training.createSession(in);
    }

    @PutMapping("/training-sessions/{id}")
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public SessionView updateSession(@PathVariable UUID id, @RequestBody SessionInput in) {
        return training.updateSession(id, in);
    }

    @PostMapping("/training-sessions/{id}/status")
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public SessionView setStatus(@PathVariable UUID id, @RequestBody StatusRequest req) {
        return training.setStatus(id, req.status(), req.version());
    }

    @GetMapping("/training-sessions/{id}/enrolments")
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public List<EnrolmentView> enrolments(@PathVariable UUID id) {
        return training.enrolments(id);
    }

    @PostMapping("/training-sessions/{id}/enrolments")
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public List<EnrolmentView> nominate(@PathVariable UUID id, @RequestBody NominateRequest req) {
        return training.nominate(id, req.employmentIds());
    }

    @PostMapping("/training-enrolments/{id}/withdraw")
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public EnrolmentView withdraw(@PathVariable UUID id) {
        return training.withdraw(id, false);
    }

    @PutMapping("/training-sessions/{id}/attendance")
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public List<EnrolmentView> attendance(@PathVariable UUID id, @RequestBody List<AttendanceLine> lines) {
        return training.recordAttendance(id, lines);
    }

    @PutMapping("/training-sessions/{id}/results")
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public List<EnrolmentView> results(@PathVariable UUID id, @RequestBody List<ResultLine> lines) {
        return training.recordResults(id, lines);
    }

    @PostMapping("/training-sessions/{id}/complete")
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public Completed complete(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return training.complete(id, req.version());
    }

    @GetMapping("/employments/{employmentId}/training-enrolments")
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public List<EnrolmentView> ofEmployment(@PathVariable UUID employmentId) {
        return training.ofEmployment(employmentId);
    }
}
