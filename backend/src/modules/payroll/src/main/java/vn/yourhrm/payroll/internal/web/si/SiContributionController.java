package vn.yourhrm.payroll.internal.web.si;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.SiContributionHistory.Month;
import vn.yourhrm.payroll.api.SiContributionHistory.Years;
import vn.yourhrm.payroll.internal.application.si.SiLedgerService;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The SI contribution history of an employment (US-PAY-064): the current row per month and type, the years of
 * contribution, and manual adjustments. Amounts in VND; rates as fractions.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/si-contributions")
class SiContributionController {

    private final SiLedgerService ledger;

    SiContributionController(SiLedgerService ledger) {
        this.ledger = ledger;
    }

    record AdjustRequest(String status, String exemptionReasonCode, BigDecimal basisAmount, BigDecimal eeAmount,
            BigDecimal erAmount, Integer version) {
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.SI_VIEW)
    public List<Month> history(@RequestParam UUID employmentId) {
        return ledger.history(employmentId);
    }

    @GetMapping("/years")
    @RequiresPermission(PayrollPermissions.SI_VIEW)
    public Years years(@RequestParam UUID employmentId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return ledger.yearsOfEmployment(employmentId, asOf);
    }

    @PostMapping("/{id}/adjustments")
    @RequiresPermission(PayrollPermissions.SI_UPDATE)
    public Month adjust(@PathVariable UUID id, @RequestBody AdjustRequest req) {
        return ledger.adjust(id, new SiLedgerService.Adjustment(req.status(), req.exemptionReasonCode(),
                req.basisAmount(), req.eeAmount(), req.erAmount()), req.version());
    }
}
