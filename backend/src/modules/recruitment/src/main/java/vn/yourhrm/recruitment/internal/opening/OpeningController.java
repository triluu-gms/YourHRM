package vn.yourhrm.recruitment.internal.opening;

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
import vn.yourhrm.recruitment.internal.opening.ContentChecker.Finding;
import vn.yourhrm.recruitment.internal.opening.OpeningService.OpeningInput;
import vn.yourhrm.recruitment.internal.opening.OpeningService.OpeningView;
import vn.yourhrm.recruitment.internal.opening.OpeningService.PostingView;
import vn.yourhrm.recruitment.internal.opening.PostingService.PostingInput;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Job openings and their postings (BR-REC-013, 016, 018, 019). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class OpeningController {

    private final OpeningService openings;
    private final PostingService postings;
    private final CareerSiteService site;

    OpeningController(OpeningService openings, PostingService postings, CareerSiteService site) {
        this.openings = openings;
        this.postings = postings;
        this.site = site;
    }

    record EndRequest(String status, String reason) {
    }

    record PublishRequest(Boolean acknowledgeWarnings, String url) {
    }

    @GetMapping("/openings")
    @RequiresPermission(RecruitmentPermissions.OPENING_VIEW)
    public List<OpeningView> list(@RequestParam(required = false) String status,
            @RequestParam(required = false) UUID requisitionId, @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return openings.list(status, requisitionId, limit, offset);
    }

    @PostMapping("/openings")
    @RequiresPermission(RecruitmentPermissions.OPENING_UPDATE)
    public ResponseEntity<OpeningView> create(@RequestBody OpeningInput in) {
        return ResponseEntity.status(201).body(openings.create(in));
    }

    @GetMapping("/openings/{id}")
    @RequiresPermission(RecruitmentPermissions.OPENING_VIEW)
    public OpeningView get(@PathVariable UUID id) {
        return openings.get(id);
    }

    @PutMapping("/openings/{id}")
    @RequiresPermission(RecruitmentPermissions.OPENING_UPDATE)
    public OpeningView update(@PathVariable UUID id, @RequestBody OpeningInput in) {
        return openings.update(id, in);
    }

    /** BR-REC-018: possibly discriminatory terms in the stored texts (advisory). */
    @GetMapping("/openings/{id}/content-check")
    @RequiresPermission(RecruitmentPermissions.OPENING_VIEW)
    public Map<String, List<Finding>> contentCheck(@PathVariable UUID id) {
        return Map.of("findings", openings.contentCheck(id));
    }

    @PostMapping("/openings/{id}/open")
    @RequiresPermission(RecruitmentPermissions.OPENING_UPDATE)
    public OpeningView open(@PathVariable UUID id) {
        return openings.open(id);
    }

    @PostMapping("/openings/{id}/hold")
    @RequiresPermission(RecruitmentPermissions.OPENING_UPDATE)
    public OpeningView hold(@PathVariable UUID id) {
        return openings.hold(id);
    }

    /** Ends the opening as CLOSED (default), FILLED or CANCELLED. */
    @PostMapping("/openings/{id}/close")
    @RequiresPermission(RecruitmentPermissions.OPENING_UPDATE)
    public OpeningView close(@PathVariable UUID id, @RequestBody(required = false) EndRequest body) {
        return openings.end(id, body == null ? null : body.status(), body == null ? null : body.reason());
    }

    @PostMapping("/openings/{id}/postings")
    @RequiresPermission(RecruitmentPermissions.POSTING_PUBLISH)
    public ResponseEntity<PostingView> createPosting(@PathVariable UUID id, @RequestBody PostingInput in) {
        return ResponseEntity.status(201).body(postings.create(id, in));
    }

    /** Publish or retry (BR-REC-016); 422 discriminatory-content until acknowledged (BR-REC-018). */
    @PostMapping("/postings/{id}/publish")
    @RequiresPermission(RecruitmentPermissions.POSTING_PUBLISH)
    public PostingView publish(@PathVariable UUID id, @RequestBody(required = false) PublishRequest body) {
        return postings.publish(id, body != null && Boolean.TRUE.equals(body.acknowledgeWarnings()),
                body == null ? null : body.url());
    }

    @PostMapping("/postings/{id}/unpublish")
    @RequiresPermission(RecruitmentPermissions.POSTING_PUBLISH)
    public PostingView unpublish(@PathVariable UUID id) {
        return postings.unpublish(id);
    }

    /** BR-REC-017: imports the board's applications for this posting. */
    @PostMapping("/postings/{id}/import-applications")
    @RequiresPermission(RecruitmentPermissions.POSTING_PUBLISH)
    public CareerSiteService.ImportResult importApplications(@PathVariable UUID id) {
        return site.importFromBoard(id);
    }

    /** Expires PUBLISHED postings whose window has passed (also meant for a scheduled job). */
    @PostMapping("/postings/expire-due")
    @RequiresPermission(RecruitmentPermissions.POSTING_PUBLISH)
    public Map<String, Integer> expireDue() {
        return Map.of("expired", postings.expireDue());
    }
}
