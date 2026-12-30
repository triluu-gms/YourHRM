package vn.yourhrm.recruitment.internal.candidate;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.CandidateInput;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.CandidateView;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.ContactView;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.CreateResult;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.DuplicateView;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.SearchPage;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.SearchQuery;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Candidate profiles: search, create, change, reveal P3, identity document, duplicates (BR-REC-020..025). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/candidates")
class CandidateController {

    private final CandidateService candidates;
    private final CandidateFileService files;
    private final CandidateMergeService merges;
    private final AuthorizationService authz;

    CandidateController(CandidateService candidates, CandidateFileService files, CandidateMergeService merges,
            AuthorizationService authz) {
        this.candidates = candidates;
        this.files = files;
        this.merges = merges;
        this.authz = authz;
    }

    record MergeRequest(@NotNull UUID mergedId) {
    }

    record ConfirmParseRequest(@Valid @NotNull CandidateRequest fields, @NotNull Integer candidateVersion) {
    }

    record CandidateRequest(@Size(max = 100) String familyName, @Size(max = 100) String middleName,
            @Size(max = 100) String givenName, @Size(max = 300) String fullName, LocalDate birthDate,
            @Size(max = 20) String genderCode, @Size(min = 2, max = 2) String nationalityCode,
            @Email @Size(max = 254) String email, @Size(max = 30) String phone, @Size(max = 500) String address,
            Map<String, Object> profile, @Size(max = 100) List<@Size(max = 100) String> skills,
            @Size(max = 50) List<@Size(max = 60) String> tags, @PositiveOrZero BigDecimal expectedSalaryAmount,
            String expectedSalaryBasis, @PositiveOrZero Integer noticePeriodDays, String sourceChannel,
            Integer version) {

        CandidateInput input() {
            return new CandidateInput(familyName, middleName, givenName, fullName, birthDate, genderCode,
                    nationalityCode, email, phone, address, profile, skills, tags, expectedSalaryAmount,
                    expectedSalaryBasis, noticePeriodDays, sourceChannel);
        }
    }

    record IdentityDocumentRequest(@NotBlank String type, @NotBlank @Size(max = 30) String number,
            @NotNull Integer version) {
    }

    record DuplicatesView(List<DuplicateView> matches, boolean employeeCheckAvailable) {
    }

    @GetMapping
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_VIEW)
    public SearchPage search(@RequestParam(required = false) String q,
            @RequestParam(required = false) List<String> skills, @RequestParam(required = false) List<String> tags,
            @RequestParam(required = false) String source, @RequestParam(required = false) String status,
            @RequestParam(required = false) String nationality, @RequestParam(required = false) UUID openingId,
            @RequestParam(required = false) String stageType, @RequestParam(required = false) UUID talentPoolId,
            @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) {
        return candidates.search(new SearchQuery(q, skills, tags, source, status, nationality, openingId, stageType,
                talentPoolId, limit, offset));
    }

    @PostMapping
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MANAGE)
    public ResponseEntity<CreateResult> create(@Valid @RequestBody CandidateRequest req) {
        CreateResult r = candidates.create(req.input(), comp());
        return ResponseEntity.created(URI.create("/api/v1/recruitment/candidates/" + r.candidate().id())).body(r);
    }

    @GetMapping("/{id}")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_VIEW)
    public CandidateView get(@PathVariable UUID id) {
        return candidates.get(id);
    }

    @PutMapping("/{id}")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MANAGE)
    public CandidateView update(@PathVariable UUID id, @Valid @RequestBody CandidateRequest req) {
        if (req.version() == null) {
            throw vn.yourhrm.shared.common.error.ApiException.unprocessable("version-required", "version is required");
        }
        return candidates.update(id, req.input(), req.version(), comp());
    }

    /** The plain contact data and identity document; audited (BR-REC-063). */
    @GetMapping("/{id}/contact")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_VIEW_SENSITIVE)
    public ContactView contact(@PathVariable UUID id) {
        return candidates.reveal(id);
    }

    /** CCCD / passport, only from the offer stage (BR-REC-021). */
    @PutMapping("/{id}/identity-document")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MANAGE)
    public CandidateView identityDocument(@PathVariable UUID id, @Valid @RequestBody IdentityDocumentRequest req) {
        return candidates.setIdentityDocument(id, req.type(), req.number(), req.version());
    }

    @GetMapping("/{id}/duplicates")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_VIEW)
    public DuplicatesView duplicates(@PathVariable UUID id) {
        return new DuplicatesView(candidates.duplicatesOf(id, true), candidates.employeeMatchAvailable());
    }

    // ------------------------------------------------------------------------------------------------ files

    /** Uploads a file (CV parsed at once; BR-REC-022). */
    @PostMapping(path = "/{id}/files", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MANAGE)
    public ResponseEntity<CandidateFileService.FileView> upload(@PathVariable UUID id,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            @RequestParam(defaultValue = "CV") String fileType) throws java.io.IOException {
        return ResponseEntity.status(org.springframework.http.HttpStatus.CREATED)
                .body(files.upload(id, fileType, file.getOriginalFilename(), file.getContentType(), file.getBytes()));
    }

    @GetMapping("/{id}/files")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_VIEW)
    public List<CandidateFileService.FileView> files(@PathVariable UUID id) {
        return files.list(id);
    }

    /** The parser's proposal (contacts inside: audited). */
    @GetMapping("/{id}/files/{fileId}/parsed")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MANAGE)
    public CandidateFileService.ParseProposal parsed(@PathVariable UUID id, @PathVariable UUID fileId) {
        return files.proposal(id, fileId);
    }

    /** The recruiter confirms the (corrected) parsed fields; only then the profile changes. */
    @PostMapping("/{id}/files/{fileId}/confirm")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MANAGE)
    public CandidateView confirm(@PathVariable UUID id, @PathVariable UUID fileId,
            @Valid @RequestBody ConfirmParseRequest req) {
        return files.confirm(id, fileId, req.fields().input(), req.candidateVersion());
    }

    @GetMapping("/{id}/files/{fileId}/download")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_VIEW)
    public vn.yourhrm.core.api.Documents.DownloadLink download(@PathVariable UUID id, @PathVariable UUID fileId) {
        return files.download(id, fileId);
    }

    // ------------------------------------------------------------------------------------------------ merge

    /** Merges {@code mergedId} into this candidate (human-confirmed, audited; BR-REC-023). */
    @PostMapping("/{id}/merge")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MERGE)
    public CandidateMergeService.MergeView merge(@PathVariable UUID id, @Valid @RequestBody MergeRequest req) {
        return merges.merge(id, req.mergedId());
    }

    @GetMapping("/{id}/merges")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_VIEW)
    public List<CandidateMergeService.MergeView> mergesOf(@PathVariable UUID id) {
        return merges.ofCandidate(id);
    }

    /** Reverts a merge within 30 days (RK-06). */
    @PostMapping("/merges/{mergeId}/revert")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MERGE)
    public CandidateMergeService.MergeView revert(@PathVariable UUID mergeId) {
        return merges.revert(mergeId);
    }

    private boolean comp() {
        return authz.hasPermission(RecruitmentPermissions.COMPENSATION_VIEW);
    }
}
