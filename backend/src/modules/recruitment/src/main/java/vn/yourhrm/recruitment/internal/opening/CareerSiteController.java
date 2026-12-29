package vn.yourhrm.recruitment.internal.opening;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.opening.CareerSiteService.ApplyForm;
import vn.yourhrm.recruitment.internal.opening.CareerSiteService.ApplyResult;
import vn.yourhrm.recruitment.internal.opening.CareerSiteService.Cv;
import vn.yourhrm.recruitment.internal.opening.CareerSiteService.InternalApplyForm;
import vn.yourhrm.recruitment.internal.opening.CareerSiteService.JobDetail;
import vn.yourhrm.recruitment.internal.opening.CareerSiteService.JobSummary;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Career site backend (BR-REC-014, NFR-REC-002/003) for the SSR app's service account, and the internal job board for
 * employees in ESS (BR-REC-015).
 */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class CareerSiteController {

    private final CareerSiteService site;

    CareerSiteController(CareerSiteService site) {
        this.site = site;
    }

    @GetMapping("/career-site/jobs")
    @RequiresPermission(RecruitmentPermissions.CAREER_SITE_SERVE)
    public List<JobSummary> jobs(@RequestParam(required = false) String q,
            @RequestParam(required = false) UUID locationId, @RequestParam(required = false) UUID orgUnitId,
            @RequestParam(required = false) String jobLevel, @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return site.jobs(false, q, locationId, orgUnitId, jobLevel, limit, offset);
    }

    @GetMapping("/career-site/jobs/{id}")
    @RequiresPermission(RecruitmentPermissions.CAREER_SITE_SERVE)
    public JobDetail job(@PathVariable UUID id) {
        return site.job(false, id);
    }

    /** The consent notices in effect for the apply form (BR-REC-059, P2C). */
    @GetMapping("/career-site/consent-notices")
    @RequiresPermission(RecruitmentPermissions.CAREER_SITE_SERVE)
    public List<CareerSiteService.ConsentNotice> consentNotices() {
        return site.consentNotices();
    }

    @GetMapping(path = "/career-site/sitemap.xml", produces = MediaType.APPLICATION_XML_VALUE)
    @RequiresPermission(RecruitmentPermissions.CAREER_SITE_SERVE)
    public String sitemap(@RequestParam String baseUrl) {
        return site.sitemap(baseUrl);
    }

    /** Multipart: part {@code application} (JSON {@link ApplyForm}) and part {@code cv} (the file). */
    @PostMapping(path = "/career-site/jobs/{id}/apply", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(RecruitmentPermissions.CAREER_SITE_SERVE)
    public ResponseEntity<ApplyResult> apply(@PathVariable UUID id, @RequestPart("application") ApplyForm form,
            @RequestPart(name = "cv", required = false) MultipartFile cv) throws IOException {
        return ResponseEntity.status(201).body(site.apply(id, form, cv(cv)));
    }

    @GetMapping("/internal-board/jobs")
    @RequiresPermission(RecruitmentPermissions.INTERNAL_BOARD_SELF)
    public List<JobSummary> internalJobs(@RequestParam(required = false) String q,
            @RequestParam(required = false) UUID locationId, @RequestParam(required = false) UUID orgUnitId,
            @RequestParam(required = false) String jobLevel, @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return site.jobs(true, q, locationId, orgUnitId, jobLevel, limit, offset);
    }

    @GetMapping("/internal-board/jobs/{id}")
    @RequiresPermission(RecruitmentPermissions.INTERNAL_BOARD_SELF)
    public JobDetail internalJob(@PathVariable UUID id) {
        return site.job(true, id);
    }

    @PostMapping(path = "/internal-board/jobs/{id}/apply", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(RecruitmentPermissions.INTERNAL_BOARD_SELF)
    public ResponseEntity<ApplyResult> applyInternal(@PathVariable UUID id,
            @RequestPart("application") InternalApplyForm form,
            @RequestPart(name = "cv", required = false) MultipartFile cv) throws IOException {
        return ResponseEntity.status(201).body(site.applyInternal(id, form, cv(cv)));
    }

    private static Cv cv(MultipartFile f) throws IOException {
        return f == null || f.isEmpty() ? null : new Cv(f.getOriginalFilename(), f.getBytes());
    }
}
