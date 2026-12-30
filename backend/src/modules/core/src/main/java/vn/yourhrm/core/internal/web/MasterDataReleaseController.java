package vn.yourhrm.core.internal.web;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.MasterDataReleaseNoticeService;
import vn.yourhrm.core.internal.application.MasterDataReleaseNoticeService.ReleaseDetail;
import vn.yourhrm.core.internal.application.MasterDataReleaseNoticeService.ReleaseView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Master-data releases as the tenant sees them (BR-CORE-087): what each release changed and which of the tenant's
 * records still use retired values. Not under {@code /master-data/**}, which is public reference data.
 */
@RestController
@RequestMapping("/api/v1/core/master-data-releases")
class MasterDataReleaseController {

    private final MasterDataReleaseNoticeService notices;

    MasterDataReleaseController(MasterDataReleaseNoticeService notices) {
        this.notices = notices;
    }

    @GetMapping
    @RequiresPermission(value = CorePermissions.MASTER_DATA_RELEASE_VIEW, tenantWide = true)
    public List<ReleaseView> list(@RequestParam(defaultValue = "50") int limit) {
        return notices.list(limit);
    }

    @GetMapping("/{releaseNo}")
    @RequiresPermission(value = CorePermissions.MASTER_DATA_RELEASE_VIEW, tenantWide = true)
    public ReleaseDetail get(@PathVariable long releaseNo) {
        return notices.get(releaseNo);
    }

    @PostMapping("/{releaseNo}/acknowledge")
    @RequiresPermission(value = CorePermissions.MASTER_DATA_RELEASE_VIEW, tenantWide = true)
    public ReleaseView acknowledge(@PathVariable long releaseNo) {
        return notices.acknowledge(releaseNo);
    }
}
