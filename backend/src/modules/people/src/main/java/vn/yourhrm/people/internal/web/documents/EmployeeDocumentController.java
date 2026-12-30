package vn.yourhrm.people.internal.web.documents;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.documents.EmployeeDocumentService;
import vn.yourhrm.people.internal.application.documents.EmployeeDocumentService.CategoryData;
import vn.yourhrm.people.internal.application.documents.EmployeeDocumentService.CategoryView;
import vn.yourhrm.people.internal.application.documents.EmployeeDocumentService.ChainCheck;
import vn.yourhrm.people.internal.application.documents.EmployeeDocumentService.DocumentView;
import vn.yourhrm.people.internal.application.documents.EmployeeDocumentService.HoldView;
import vn.yourhrm.people.internal.application.documents.EmployeeDocumentService.PurgeCandidate;
import vn.yourhrm.people.internal.application.documents.EmployeeDocumentService.PurgeEntry;
import vn.yourhrm.people.internal.application.documents.EmployeeDocumentService.PurgeResult;
import vn.yourhrm.people.internal.application.documents.RetentionPurgeService;
import vn.yourhrm.people.internal.application.documents.RetentionPurgeService.Candidate;
import vn.yourhrm.people.internal.application.documents.RetentionPurgeService.RunResult;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Employee document repository (BR-PPL-133, NFR-PPL-012), legal holds and the retention purge of documents and of
 * former employees (BR-PPL-154), Dev2 ppl-p2.
 */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class EmployeeDocumentController {

    private final EmployeeDocumentService documents;
    private final RetentionPurgeService purge;
    private final BusinessClock clock;

    EmployeeDocumentController(EmployeeDocumentService documents, RetentionPurgeService purge, BusinessClock clock) {
        this.documents = documents;
        this.purge = purge;
        this.clock = clock;
    }

    record CategoryRequest(@NotBlank @Size(max = 200) String nameVi, @Size(max = 200) String nameEn,
            @Min(0) @Max(100) Integer retentionYears, String retentionAnchor, Boolean statutory,
            String confidentiality, Boolean essVisible, @Size(max = 64) String retentionClassCode, Boolean active,
            Integer version) {
    }

    record VersionRequest(@NotNull Integer version) {
    }

    record HoldRequest(@Size(max = 40) String categoryCode, @NotBlank @Size(max = 2000) String reason,
            @Size(max = 200) String caseRef) {
    }

    record ReleaseRequest(@NotBlank @Size(max = 2000) String reason) {
    }

    // ------------------------------------------------------------------------------------------- categories

    @GetMapping("/document-categories")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW)
    public List<CategoryView> categories() {
        return documents.categories();
    }

    @PutMapping("/document-categories/{code}")
    @RequiresPermission(value = PeoplePermissions.DOCUMENT_CATEGORY_MANAGE, tenantWide = true)
    public CategoryView saveCategory(@PathVariable String code, @Valid @RequestBody CategoryRequest r) {
        return documents.saveCategory(code, new CategoryData(r.nameVi(), r.nameEn(), r.retentionYears(),
                r.retentionAnchor(), r.statutory(), r.confidentiality(), r.essVisible(), r.retentionClassCode(),
                r.active()), r.version());
    }

    // ------------------------------------------------------------------------------------------- repository

    @GetMapping("/persons/{personId}/documents")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW)
    public List<DocumentView> list(@PathVariable UUID personId) {
        return documents.list(personId);
    }

    @PostMapping(path = "/persons/{personId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.EMPLOYEE_DOCUMENT_MANAGE)
    public DocumentView upload(@PathVariable UUID personId, @RequestParam String categoryCode,
            @RequestParam(required = false) String title, @RequestParam(required = false) UUID employmentId,
            @RequestPart("file") MultipartFile file) throws IOException {
        return documents.upload(personId, employmentId, categoryCode, title, file.getOriginalFilename(),
                file.getContentType(), file.getBytes());
    }

    @PostMapping(path = "/employee-documents/{id}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(PeoplePermissions.EMPLOYEE_DOCUMENT_MANAGE)
    public DocumentView addVersion(@PathVariable UUID id, @RequestParam int version,
            @RequestPart("file") MultipartFile file) throws IOException {
        return documents.addVersion(id, version, file.getOriginalFilename(), file.getContentType(), file.getBytes());
    }

    @PostMapping("/employee-documents/{id}/withdraw")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_DOCUMENT_MANAGE)
    public DocumentView withdraw(@PathVariable UUID id, @Valid @RequestBody VersionRequest r) {
        return documents.withdraw(id, r.version());
    }

    @GetMapping("/employee-documents/{id}/link")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW)
    public Documents.DownloadLink link(@PathVariable UUID id, @RequestParam(required = false) Integer fileVersion) {
        return documents.link(id, fileVersion);
    }

    // ------------------------------------------------------------------------------------------- ESS

    @GetMapping("/me/employee-documents")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<DocumentView> mine() {
        return documents.mine();
    }

    @GetMapping("/me/employee-documents/{id}/link")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public Documents.DownloadLink myLink(@PathVariable UUID id) {
        return documents.myLink(id);
    }

    // ------------------------------------------------------------------------------------------- legal hold

    @GetMapping("/persons/{personId}/legal-holds")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW)
    public List<HoldView> holds(@PathVariable UUID personId) {
        return documents.holds(personId);
    }

    @PostMapping("/persons/{personId}/legal-holds")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.LEGAL_HOLD_MANAGE)
    public HoldView placeHold(@PathVariable UUID personId, @Valid @RequestBody HoldRequest r) {
        return documents.placeHold(personId, r.categoryCode(), r.reason(), r.caseRef());
    }

    @PostMapping("/legal-holds/{id}/release")
    @RequiresPermission(PeoplePermissions.LEGAL_HOLD_MANAGE)
    public HoldView release(@PathVariable UUID id, @Valid @RequestBody ReleaseRequest r) {
        return documents.releaseHold(id, r.reason());
    }

    // ------------------------------------------------------------------------------------------- retention

    @GetMapping("/retention/documents/due")
    @RequiresPermission(value = PeoplePermissions.RETENTION_EXECUTE, tenantWide = true)
    public List<PurgeCandidate> documentsDue(@RequestParam(required = false) LocalDate asOf) {
        return documents.purgeCandidates(asOf == null ? clock.today() : asOf);
    }

    @PostMapping("/retention/documents/purge")
    @RequiresPermission(value = PeoplePermissions.RETENTION_EXECUTE, tenantWide = true)
    public PurgeResult purgeDocuments() {
        return documents.purge(clock.today());
    }

    @GetMapping("/retention/persons/due")
    @RequiresPermission(value = PeoplePermissions.RETENTION_EXECUTE, tenantWide = true)
    public List<Candidate> personsDue(@RequestParam(required = false) LocalDate asOf) {
        return purge.candidates(asOf == null ? clock.today() : asOf);
    }

    @PostMapping("/retention/persons/purge")
    @RequiresPermission(value = PeoplePermissions.RETENTION_EXECUTE, tenantWide = true)
    public RunResult purgePersons() {
        return purge.run(clock.today());
    }

    @GetMapping("/retention/purge-log")
    @RequiresPermission(value = PeoplePermissions.RETENTION_EXECUTE, tenantWide = true)
    public List<PurgeEntry> purgeLog(@RequestParam(required = false) UUID personId) {
        return documents.purgeLog(personId);
    }

    @GetMapping("/retention/purge-log/verify")
    @RequiresPermission(value = PeoplePermissions.RETENTION_EXECUTE, tenantWide = true)
    public ChainCheck verify() {
        return documents.verifyChain();
    }
}
