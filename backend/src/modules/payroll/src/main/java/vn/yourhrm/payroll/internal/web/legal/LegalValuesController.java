package vn.yourhrm.payroll.internal.web.legal;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.legal.RunConfigSnapshotService;
import vn.yourhrm.payroll.internal.application.legal.RunConfigSnapshotService.LegalValuesView;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The legal parameter values the payroll configuration of a legal entity uses in a period, as a run would freeze them
 * (BR-PAY-010, US-PAY-024): read-only preview from the Legal Parameter Service, with the pack stamp, the keys missing
 * in the pack and those that change inside the period.
 */
@Baseline("baseline.legal_params")
@RestController
@RequestMapping("/api/v1/payroll/legal-values")
class LegalValuesController {

    private final RunConfigSnapshotService service;

    LegalValuesController(RunConfigSnapshotService service) {
        this.service = service;
    }

    /** {@code from} and {@code to} inclusive; {@code key} adds keys not referenced by the configuration. */
    @GetMapping
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public LegalValuesView preview(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "key", required = false) List<String> keys) {
        return service.preview(legalEntityId, from, to, keys);
    }
}
