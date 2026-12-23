package vn.yourhrm.people.internal.web.offboarding;

import jakarta.validation.Valid;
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
import vn.yourhrm.people.internal.application.offboarding.OffboardingService;
import vn.yourhrm.people.internal.application.offboarding.OffboardingService.AssetRequest;
import vn.yourhrm.people.internal.application.offboarding.OffboardingService.AssetView;
import vn.yourhrm.people.internal.application.offboarding.OffboardingService.ExitInterviewRequest;
import vn.yourhrm.people.internal.application.offboarding.OffboardingService.ExitInterviewView;
import vn.yourhrm.people.internal.application.offboarding.OffboardingService.HandoverRequest;
import vn.yourhrm.people.internal.application.offboarding.OffboardingService.HandoverView;
import vn.yourhrm.people.internal.application.offboarding.OffboardingService.Overview;
import vn.yourhrm.people.internal.application.offboarding.PostSeparationService;
import vn.yourhrm.people.internal.application.offboarding.PostSeparationService.ObligationView;
import vn.yourhrm.people.internal.application.offboarding.PostSeparationService.OpenObligation;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Offboarding hand-over (BR-PPL-062: assets, hand-over minutes, clearances through the OFFBOARDING checklist, exit
 * interview) and post-separation obligations (BR-PPL-076) of a separation.
 */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class OffboardingController {

    private final OffboardingService offboarding;
    private final PostSeparationService obligations;

    OffboardingController(OffboardingService offboarding, PostSeparationService obligations) {
        this.offboarding = offboarding;
        this.obligations = obligations;
    }

    record RequestDate(LocalDate requestedOn, @NotNull Integer version) {
    }

    record CompleteRequest(LocalDate doneOn, UUID documentId, String note, @NotNull Integer version) {
    }

    record WaiveRequest(String note, @NotNull Integer version) {
    }

    record NewObligation(String code, String title, LocalDate dueDate) {
    }

    record RehireRequest(@NotNull Boolean eligible) {
    }

    // ------------------------------------------------------------------------------------------- offboarding

    @GetMapping("/separations/{separationId}/offboarding")
    @RequiresPermission(PeoplePermissions.OFFBOARDING_VIEW)
    public Overview overview(@PathVariable UUID separationId) {
        return offboarding.overview(separationId);
    }

    @PostMapping("/separations/{separationId}/offboarding/assets")
    @RequiresPermission(PeoplePermissions.OFFBOARDING_UPDATE)
    public ResponseEntity<AssetView> addAsset(@PathVariable UUID separationId, @RequestBody AssetRequest req) {
        return ResponseEntity.status(201).body(offboarding.addAsset(separationId, req));
    }

    @PutMapping("/separations/{separationId}/offboarding/assets/{assetId}")
    @RequiresPermission(PeoplePermissions.OFFBOARDING_UPDATE)
    public AssetView updateAsset(@PathVariable UUID separationId, @PathVariable UUID assetId,
            @RequestBody AssetRequest req) {
        return offboarding.updateAsset(separationId, assetId, req);
    }

    @PutMapping("/separations/{separationId}/offboarding/handover")
    @RequiresPermission(PeoplePermissions.OFFBOARDING_UPDATE)
    public HandoverView saveHandover(@PathVariable UUID separationId, @RequestBody HandoverRequest req) {
        return offboarding.saveHandover(separationId, req);
    }

    @PostMapping(value = "/separations/{separationId}/offboarding/handover/signed",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(PeoplePermissions.OFFBOARDING_UPDATE)
    public HandoverView signHandover(@PathVariable UUID separationId, @RequestParam("file") MultipartFile file)
            throws IOException {
        return offboarding.signHandover(separationId, file.getOriginalFilename(), file.getContentType(),
                file.getBytes());
    }

    @PostMapping("/separations/{separationId}/offboarding/exit-interview")
    @RequiresPermission(PeoplePermissions.OFFBOARDING_UPDATE)
    public ExitInterviewView recordExitInterview(@PathVariable UUID separationId,
            @RequestBody ExitInterviewRequest req) {
        return offboarding.recordInterview(separationId, req);
    }

    @PostMapping("/separations/{separationId}/offboarding/exit-interview/invite")
    @RequiresPermission(PeoplePermissions.OFFBOARDING_UPDATE)
    public Overview inviteExitInterview(@PathVariable UUID separationId) {
        offboarding.invite(separationId, false);
        return offboarding.overview(separationId);
    }

    // ------------------------------------------------------------------------------------------- ESS

    @GetMapping("/me/exit-interview")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public ResponseEntity<ExitInterviewView> myExitInterview() {
        return offboarding.myExitInterview().map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/me/exit-interview")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ExitInterviewView submitMyExitInterview(@RequestBody ExitInterviewRequest req) {
        return offboarding.submitOwn(req);
    }

    // ------------------------------------------------------------------------------------------- post-separation

    @GetMapping("/post-separation/obligations")
    @RequiresPermission(PeoplePermissions.POST_SEPARATION_VIEW)
    public List<OpenObligation> openObligations(@RequestParam(defaultValue = "false") boolean overdueOnly) {
        return obligations.openList(overdueOnly);
    }

    @GetMapping("/separations/{separationId}/post-separation")
    @RequiresPermission(PeoplePermissions.POST_SEPARATION_VIEW)
    public PostSeparationService.Overview postSeparation(@PathVariable UUID separationId) {
        return obligations.overview(separationId);
    }

    @PostMapping("/separations/{separationId}/post-separation/obligations")
    @RequiresPermission(PeoplePermissions.POST_SEPARATION_UPDATE)
    public ResponseEntity<ObligationView> addObligation(@PathVariable UUID separationId,
            @RequestBody NewObligation req) {
        return ResponseEntity.status(201).body(obligations.add(separationId, req.code(), req.title(), req.dueDate()));
    }

    @PostMapping("/separations/{separationId}/post-separation/rehire-eligibility")
    @RequiresPermission(PeoplePermissions.POST_SEPARATION_UPDATE)
    public PostSeparationService.Overview rehire(@PathVariable UUID separationId,
            @Valid @RequestBody RehireRequest req) {
        return obligations.setRehireEligible(separationId, req.eligible());
    }

    @PostMapping("/post-separation/obligations/{id}/request")
    @RequiresPermission(PeoplePermissions.POST_SEPARATION_UPDATE)
    public ObligationView recordRequest(@PathVariable UUID id, @Valid @RequestBody RequestDate req) {
        return obligations.recordRequest(id, req.requestedOn(), req.version());
    }

    @PostMapping("/post-separation/obligations/{id}/complete")
    @RequiresPermission(PeoplePermissions.POST_SEPARATION_UPDATE)
    public ObligationView complete(@PathVariable UUID id, @Valid @RequestBody CompleteRequest req) {
        return obligations.complete(id, req.doneOn(), req.documentId(), req.note(), req.version());
    }

    @PostMapping("/post-separation/obligations/{id}/waive")
    @RequiresPermission(PeoplePermissions.POST_SEPARATION_UPDATE)
    public ObligationView waive(@PathVariable UUID id, @Valid @RequestBody WaiveRequest req) {
        return obligations.waive(id, req.note(), req.version());
    }

    @PostMapping(value = "/post-separation/obligations/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(PeoplePermissions.POST_SEPARATION_UPDATE)
    public ResponseEntity<DocumentView> upload(@PathVariable UUID id, @RequestParam("file") MultipartFile file)
            throws IOException {
        return ResponseEntity.status(201).body(obligations.upload(id, file.getOriginalFilename(),
                file.getContentType(), file.getBytes()));
    }
}
