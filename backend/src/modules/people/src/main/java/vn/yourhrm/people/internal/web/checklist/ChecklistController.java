package vn.yourhrm.people.internal.web.checklist;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.checklist.ChecklistService;
import vn.yourhrm.people.internal.application.checklist.ChecklistService.ChecklistView;
import vn.yourhrm.people.internal.application.checklist.ChecklistService.Dashboard;
import vn.yourhrm.people.internal.application.checklist.ChecklistService.MyTask;
import vn.yourhrm.people.internal.application.checklist.ChecklistService.NewTask;
import vn.yourhrm.people.internal.application.checklist.ChecklistTemplateService;
import vn.yourhrm.people.internal.application.checklist.ChecklistTemplateService.TemplateRequest;
import vn.yourhrm.people.internal.application.checklist.ChecklistTemplateService.TemplateView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Checklist templates, employee checklists, the dashboard and task actions (BR-PPL-060/062/063). Task actions are
 * checked per task by the service (HR, named owner, line manager, owning role); the employee's own tasks are under
 * {@code /me}.
 */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class ChecklistController {

    private final ChecklistTemplateService templates;
    private final ChecklistService checklists;

    ChecklistController(ChecklistTemplateService templates, ChecklistService checklists) {
        this.templates = templates;
        this.checklists = checklists;
    }

    record OpenRequest(@NotBlank String eventType, UUID templateId, LocalDate anchorDate) {
    }

    record CompleteRequest(String note, UUID documentId, @NotNull Integer version) {
    }

    record ReasonRequest(@NotBlank String reason, @NotNull Integer version) {
    }

    record VersionRequest(@NotNull Integer version) {
    }

    record AssignRequest(UUID ownerUserId, LocalDate dueDate, @NotNull Integer version) {
    }

    // ----------------------------------------------------------------------------------------- templates

    @GetMapping("/checklist-templates")
    @RequiresPermission(PeoplePermissions.CHECKLIST_TEMPLATE_VIEW)
    public List<TemplateView> templates(@RequestParam(required = false) String eventType) {
        return templates.list(eventType);
    }

    @GetMapping("/checklist-templates/{id}")
    @RequiresPermission(PeoplePermissions.CHECKLIST_TEMPLATE_VIEW)
    public TemplateView template(@PathVariable UUID id) {
        return templates.get(id);
    }

    @PostMapping("/checklist-templates")
    @RequiresPermission(PeoplePermissions.CHECKLIST_TEMPLATE_UPDATE)
    public ResponseEntity<TemplateView> createTemplate(@RequestBody TemplateRequest req) {
        return ResponseEntity.status(201).body(templates.create(req));
    }

    @PutMapping("/checklist-templates/{id}")
    @RequiresPermission(PeoplePermissions.CHECKLIST_TEMPLATE_UPDATE)
    public TemplateView updateTemplate(@PathVariable UUID id, @RequestBody TemplateRequest req) {
        return templates.update(id, req);
    }

    // ----------------------------------------------------------------------------------------- checklists

    @GetMapping("/checklists/dashboard")
    @RequiresPermission(PeoplePermissions.CHECKLIST_VIEW)
    public Dashboard dashboard(@RequestParam(required = false) String eventType,
            @RequestParam(defaultValue = "false") boolean overdueOnly,
            @RequestParam(required = false) UUID legalEntityId,
            @RequestParam(defaultValue = "false") boolean includeClosed) {
        return checklists.dashboard(eventType, overdueOnly, legalEntityId, includeClosed);
    }

    @GetMapping("/employments/{employmentId}/checklists")
    @RequiresPermission(PeoplePermissions.CHECKLIST_VIEW)
    public List<ChecklistView> forEmployment(@PathVariable UUID employmentId) {
        return checklists.forEmployment(employmentId);
    }

    @PostMapping("/employments/{employmentId}/checklists")
    @RequiresPermission(PeoplePermissions.CHECKLIST_UPDATE)
    public ResponseEntity<ChecklistView> open(@PathVariable UUID employmentId, @Valid @RequestBody OpenRequest req) {
        return ResponseEntity.status(201).body(checklists.openManually(employmentId, req.eventType(),
                req.templateId(), req.anchorDate(), null));
    }

    @GetMapping("/checklists/{id}")
    @RequiresPermission(PeoplePermissions.CHECKLIST_VIEW)
    public ChecklistView get(@PathVariable UUID id) {
        return checklists.get(id);
    }

    @PostMapping("/checklists/{id}/cancel")
    @RequiresPermission(PeoplePermissions.CHECKLIST_UPDATE)
    public ChecklistView cancel(@PathVariable UUID id, @Valid @RequestBody ReasonRequest req) {
        return checklists.cancel(id, req.reason(), req.version());
    }

    @PostMapping("/checklists/{id}/tasks")
    @RequiresPermission(PeoplePermissions.CHECKLIST_UPDATE)
    public ChecklistView addTask(@PathVariable UUID id, @RequestBody NewTask req) {
        return checklists.addTask(id, req);
    }

    // ----------------------------------------------------------------------------------------- tasks

    @GetMapping("/checklist-tasks/mine")
    @RequiresPermission(PeoplePermissions.CHECKLIST_TASK_UPDATE)
    public List<MyTask> mine() {
        return checklists.myTasks();
    }

    @PostMapping("/checklist-tasks/{taskId}/complete")
    @RequiresPermission(PeoplePermissions.CHECKLIST_TASK_UPDATE)
    public ChecklistView complete(@PathVariable UUID taskId, @Valid @RequestBody CompleteRequest req) {
        return checklists.complete(taskId, req.note(), req.documentId(), req.version());
    }

    @PostMapping("/checklist-tasks/{taskId}/waive")
    @RequiresPermission(PeoplePermissions.CHECKLIST_TASK_UPDATE)
    public ChecklistView waive(@PathVariable UUID taskId, @Valid @RequestBody ReasonRequest req) {
        return checklists.waive(taskId, req.reason(), req.version());
    }

    @PostMapping("/checklist-tasks/{taskId}/reopen")
    @RequiresPermission(PeoplePermissions.CHECKLIST_UPDATE)
    public ChecklistView reopen(@PathVariable UUID taskId, @Valid @RequestBody VersionRequest req) {
        return checklists.reopen(taskId, req.version());
    }

    @PostMapping("/checklist-tasks/{taskId}/assign")
    @RequiresPermission(PeoplePermissions.CHECKLIST_UPDATE)
    public ChecklistView assign(@PathVariable UUID taskId, @Valid @RequestBody AssignRequest req) {
        return checklists.assign(taskId, req.ownerUserId(), req.dueDate(), req.version());
    }

    @PostMapping(value = "/checklist-tasks/{taskId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(PeoplePermissions.CHECKLIST_TASK_UPDATE)
    public ResponseEntity<DocumentView> upload(@PathVariable UUID taskId, @RequestParam("file") MultipartFile file)
            throws IOException {
        return ResponseEntity.status(201).body(checklists.uploadEvidence(taskId, file.getOriginalFilename(),
                file.getContentType(), file.getBytes()));
    }

    // ----------------------------------------------------------------------------------------- ESS

    @GetMapping("/me/checklist-tasks")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<MyTask> myOwnTasks() {
        return checklists.myTasks();
    }

    @PostMapping("/me/checklist-tasks/{taskId}/complete")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ChecklistView completeOwn(@PathVariable UUID taskId, @Valid @RequestBody CompleteRequest req) {
        return checklists.complete(taskId, req.note(), req.documentId(), req.version());
    }

    @PostMapping(value = "/me/checklist-tasks/{taskId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ResponseEntity<DocumentView> uploadOwn(@PathVariable UUID taskId, @RequestParam("file") MultipartFile file)
            throws IOException {
        return ResponseEntity.status(201).body(checklists.uploadEvidence(taskId, file.getOriginalFilename(),
                file.getContentType(), file.getBytes()));
    }
}
