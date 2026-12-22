package vn.yourhrm.people.internal.web.training;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
import vn.yourhrm.people.internal.application.training.TrainingComplianceService;
import vn.yourhrm.people.internal.application.training.TrainingComplianceService.ComplianceRow;
import vn.yourhrm.people.internal.application.training.TrainingComplianceService.RecordInput;
import vn.yourhrm.people.internal.application.training.TrainingComplianceService.RecordView;
import vn.yourhrm.people.internal.application.training.TrainingComplianceService.RequirementInput;
import vn.yourhrm.people.internal.application.training.TrainingComplianceService.RequirementView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Mandatory training rules, training records and the compliance report (BR-PPL-102). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class TrainingComplianceController {

    private final TrainingComplianceService compliance;

    TrainingComplianceController(TrainingComplianceService compliance) {
        this.compliance = compliance;
    }

    @GetMapping("/training-requirements")
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public List<RequirementView> requirements() {
        return compliance.requirements();
    }

    @PostMapping("/training-requirements")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public RequirementView create(@RequestBody RequirementInput in) {
        return compliance.createRequirement(in);
    }

    @PutMapping("/training-requirements/{id}")
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public RequirementView update(@PathVariable UUID id, @RequestBody RequirementInput in) {
        return compliance.updateRequirement(id, in);
    }

    @GetMapping("/training-compliance")
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public List<ComplianceRow> report(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false) UUID legalEntityId, @RequestParam(required = false) String status) {
        return compliance.compliance(asOf, legalEntityId, status);
    }

    @GetMapping("/training-compliance/export")
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public ResponseEntity<byte[]> export(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false) UUID legalEntityId, @RequestParam(required = false) String status) {
        byte[] body = compliance.complianceCsv(asOf, legalEntityId, status).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"training-compliance.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8)).body(body);
    }

    @GetMapping("/employments/{employmentId}/training-records")
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public List<RecordView> records(@PathVariable UUID employmentId) {
        return compliance.records(employmentId);
    }

    @PostMapping("/training-records")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.TRAINING_UPDATE)
    public RecordView addRecord(@RequestBody RecordInput in) {
        return compliance.addRecord(in);
    }
}
