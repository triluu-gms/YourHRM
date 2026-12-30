package vn.yourhrm.payroll.internal.web.gl;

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
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.gl.GlMappingService;
import vn.yourhrm.payroll.internal.application.gl.GlMappingService.MappingInput;
import vn.yourhrm.payroll.internal.application.gl.GlMappingService.MappingView;
import vn.yourhrm.payroll.internal.application.gl.GlMappingService.UnmappedComponent;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.Journal;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.ResultLine;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * GL mappings (US-PAY-101, BR-PAY-113): list, create, change (incl. end-dating), the components without a mapping
 * for a legal entity, and a journal preview of sample lines. Scope is checked per legal entity in the service.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/gl-mappings")
class GlMappingController {

    private final GlMappingService service;
    private final EntitlementCheck entitlement;

    GlMappingController(GlMappingService service, EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.service = service;
    }

    record MappingRequest(UUID legalEntityId, String componentCode, String costCategory, String chartOfAccounts,
            String debitAccount, String creditAccount, Map<String, String> segmentRules, LocalDate validFrom,
            LocalDate validTo, Integer version) {

        MappingInput toInput() {
            return new MappingInput(legalEntityId, componentCode, costCategory, chartOfAccounts, debitAccount,
                    creditAccount, segmentRules, validFrom, validTo);
        }
    }

    record PreviewRequest(UUID legalEntityId, LocalDate postingDate, List<ResultLine> lines) {
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.GL_VIEW)
    public List<MappingView> list(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) String componentCode, @RequestParam(required = false) LocalDate asOf) {
        return service.list(legalEntityId, componentCode, asOf);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.GL_VIEW)
    public MappingView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.GL_UPDATE)
    public ResponseEntity<MappingView> create(@RequestBody MappingRequest req) {
        entitlement.requireChange("module.pay", req.legalEntityId());
        MappingView v = service.create(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/gl-mappings/" + v.id())).body(v);
    }

    @PutMapping("/{id}")
    @RequiresPermission(PayrollPermissions.GL_UPDATE)
    public MappingView update(@PathVariable UUID id, @RequestBody MappingRequest req) {
        entitlement.requireChange("module.pay", req.legalEntityId());
        if (req.version() == null) {
            throw ApiException.unprocessable("version-required", "The version of the mapping is required");
        }
        return service.update(id, req.toInput(), req.version());
    }

    /** Components that post and have no mapping in force for the legal entity on {@code asOf}. */
    @GetMapping("/unmapped")
    @RequiresPermission(PayrollPermissions.GL_VIEW)
    public List<UnmappedComponent> unmapped(@RequestParam UUID legalEntityId, @RequestParam LocalDate asOf) {
        return service.unmapped(legalEntityId, asOf);
    }

    /** The journal of the given lines with the legal entity's mappings (nothing is stored). */
    @PostMapping("/preview-journal")
    @RequiresPermission(PayrollPermissions.GL_VIEW)
    public Journal preview(@RequestBody PreviewRequest req) {
        entitlement.requireRead("module.pay", req.legalEntityId());
        return service.previewJournal(req.legalEntityId(), req.postingDate(),
                req.lines() == null ? List.of() : req.lines());
    }
}
