package vn.yourhrm.payroll.internal.web.pit;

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
import vn.yourhrm.payroll.internal.application.pit.PitDeclarationService;
import vn.yourhrm.payroll.internal.application.pit.PitDeclarationService.DeclarationView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** 05/KK-TNCN returns of a legal entity (US-PAY-078): generate, list, XML for eTax, mark submitted, cancel. */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit/declarations")
class PitDeclarationController {

    record Submission(String submissionRef) {
    }

    private final PitDeclarationService declarations;

    PitDeclarationController(PitDeclarationService declarations) {
        this.declarations = declarations;
    }

    @PostMapping("/generate")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public DeclarationView generate(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate month) {
        return declarations.generate(legalEntityId, month);
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public List<DeclarationView> list(@RequestParam UUID legalEntityId,
            @RequestParam(required = false) Integer taxYear) {
        return declarations.list(legalEntityId, taxYear);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public DeclarationView get(@PathVariable UUID id) {
        return declarations.get(id);
    }

    @GetMapping("/{id}/xml")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public ResponseEntity<byte[]> xml(@PathVariable UUID id) {
        PitDeclarationService.Export x = declarations.export(id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_XML)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + x.fileName() + "\"")
                .body(x.xml());
    }

    @PostMapping("/{id}/submitted")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public DeclarationView submitted(@PathVariable UUID id, @RequestBody(required = false) Submission s) {
        return declarations.submitted(id, s == null ? null : s.submissionRef());
    }

    @PostMapping("/{id}/cancel")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public DeclarationView cancel(@PathVariable UUID id) {
        return declarations.cancel(id);
    }
}
