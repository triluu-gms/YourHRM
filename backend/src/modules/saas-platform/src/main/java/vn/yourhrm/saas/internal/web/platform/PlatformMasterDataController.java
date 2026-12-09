package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.MASTER_DATA_APPROVER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.MASTER_DATA_AUTHOR;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.UUID;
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
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.yourhrm.saas.internal.application.masterdata.MasterDataReleaseService;
import vn.yourhrm.saas.internal.application.masterdata.MasterDataReleaseService.DatasetDiff;
import vn.yourhrm.saas.internal.application.masterdata.MasterDataReleaseService.Draft;
import vn.yourhrm.saas.internal.application.masterdata.MasterDataReleaseService.Issue;
import vn.yourhrm.saas.internal.application.masterdata.MasterDataReleaseService.ReleaseView;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Global master-data releases, operator back-office (BR-SAAS-032, US-SAAS-014/015). */
@RestController
@RequestMapping("/api/v1/platform/master-data/releases")
class PlatformMasterDataController {

    record Review(String note) {
    }

    private static final MediaType XLSX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final MasterDataReleaseService releases;

    PlatformMasterDataController(MasterDataReleaseService releases) {
        this.releases = releases;
    }

    @GetMapping
    @RequiresPlatformRole({MASTER_DATA_AUTHOR, MASTER_DATA_APPROVER})
    public List<ReleaseView> list(@RequestParam(required = false) String status) {
        return OperatorCall.call(() -> releases.list(status));
    }

    @GetMapping("/template")
    @RequiresPlatformRole({MASTER_DATA_AUTHOR, MASTER_DATA_APPROVER})
    public ResponseEntity<byte[]> template() {
        return ResponseEntity.ok().contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"master-data-release.xlsx\"")
                .body(releases.template());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(MASTER_DATA_AUTHOR)
    public ReleaseView create(@RequestBody Draft body) {
        String name = OperatorName.current();
        return OperatorCall.call(() -> releases.create(body, name));
    }

    @GetMapping("/{id}")
    @RequiresPlatformRole({MASTER_DATA_AUTHOR, MASTER_DATA_APPROVER})
    public ReleaseView get(@PathVariable UUID id) {
        return OperatorCall.call(() -> releases.get(id));
    }

    @PutMapping("/{id}")
    @RequiresPlatformRole(MASTER_DATA_AUTHOR)
    public ReleaseView update(@PathVariable UUID id, @RequestBody Draft body) {
        return OperatorCall.call(() -> releases.update(id, body));
    }

    @PostMapping(path = "/{id}/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPlatformRole(MASTER_DATA_AUTHOR)
    public ReleaseView upload(@PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return OperatorCall.call(() -> releases.upload(id, bytes));
    }

    @GetMapping("/{id}/validation")
    @RequiresPlatformRole({MASTER_DATA_AUTHOR, MASTER_DATA_APPROVER})
    public List<Issue> validation(@PathVariable UUID id) {
        return OperatorCall.call(() -> releases.validation(id));
    }

    @GetMapping("/{id}/diff")
    @RequiresPlatformRole({MASTER_DATA_AUTHOR, MASTER_DATA_APPROVER})
    public List<DatasetDiff> diff(@PathVariable UUID id) {
        return OperatorCall.call(() -> releases.diff(id));
    }

    @PostMapping("/{id}/submit")
    @RequiresPlatformRole(MASTER_DATA_AUTHOR)
    public ReleaseView submit(@PathVariable UUID id) {
        return OperatorCall.call(() -> releases.submit(id));
    }

    @PostMapping("/{id}/approve")
    @RequiresPlatformRole(MASTER_DATA_APPROVER)
    public ReleaseView approve(@PathVariable UUID id, @RequestBody(required = false) Review body) {
        return OperatorCall.call(() -> releases.review(id, true, body == null ? null : body.note()));
    }

    @PostMapping("/{id}/return")
    @RequiresPlatformRole(MASTER_DATA_APPROVER)
    public ReleaseView sendBack(@PathVariable UUID id, @RequestBody Review body) {
        return OperatorCall.call(() -> releases.review(id, false, body == null ? null : body.note()));
    }

    @PostMapping("/{id}/publish")
    @RequiresPlatformRole(MASTER_DATA_APPROVER)
    public ReleaseView publish(@PathVariable UUID id) {
        return OperatorCall.call(() -> releases.publish(id));
    }

    @PostMapping("/{id}/withdraw")
    @RequiresPlatformRole({MASTER_DATA_AUTHOR, MASTER_DATA_APPROVER})
    public ReleaseView withdraw(@PathVariable UUID id) {
        return OperatorCall.call(() -> releases.withdraw(id));
    }
}
