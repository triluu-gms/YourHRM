package vn.yourhrm.payroll.internal.web.si;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.si.C12ReconciliationService;
import vn.yourhrm.payroll.internal.application.si.C12ReconciliationService.Reconciliation;
import vn.yourhrm.payroll.internal.application.si.SiDeclarationService;
import vn.yourhrm.payroll.internal.application.si.SiDeclarationService.DeclarationView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * VSS declarations D02-LT / TK1-TS of a legal entity's month (BR-PAY-047): generate, read and download the Excel
 * file to upload through the customer's I-VAN. The file holds P3 identifiers and is never stored.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/si-declarations")
class SiDeclarationController {

    private static final MediaType XLSX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final SiDeclarationService declarations;
    private final C12ReconciliationService c12;
    private final EntitlementCheck entitlement;

    SiDeclarationController(SiDeclarationService declarations, C12ReconciliationService c12,
            EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.declarations = declarations;
        this.c12 = c12;
    }

    /** The C12-TS reconciliation of a month (the notice is imported with Core's import type PAY_C12_TS). */
    @GetMapping("/c12")
    @RequiresPermission(PayrollPermissions.SI_DECLARATION)
    public Reconciliation c12(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate month) {
        return c12.reconciliation(legalEntityId, month);
    }

    record GenerateRequest(UUID legalEntityId, LocalDate month, String formCode) {
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.SI_DECLARATION)
    public List<DeclarationView> list(@RequestParam UUID legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate month) {
        return declarations.list(legalEntityId, month);
    }

    @PostMapping("/generate")
    @RequiresPermission(PayrollPermissions.SI_DECLARATION)
    public DeclarationView generate(@RequestBody GenerateRequest req) {
        entitlement.requireChange("module.pay", req.legalEntityId());
        return declarations.generate(req.legalEntityId(), req.month(), req.formCode());
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.SI_DECLARATION)
    public DeclarationView get(@PathVariable UUID id) {
        return declarations.get(id);
    }

    @GetMapping("/{id}/file")
    @RequiresPermission(PayrollPermissions.SI_DECLARATION)
    public ResponseEntity<byte[]> file(@PathVariable UUID id) {
        DeclarationView d = declarations.get(id);
        byte[] file = declarations.export(id);
        String name = d.formCode() + "_" + d.siUnitCode() + "_" + d.month().toString().substring(0, 7) + "_"
                + d.seqNo() + ".xlsx";
        return ResponseEntity.ok().contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"").body(file);
    }
}
