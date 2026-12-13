package vn.yourhrm.payroll.internal.web.pit;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.PitLedgerService;
import vn.yourhrm.payroll.internal.application.pit.PitLedgerService.MonthlyReport;
import vn.yourhrm.payroll.internal.application.pit.PitLedgerService.Recalculation;
import vn.yourhrm.payroll.internal.application.pit.PitLedgerService.YtdStatement;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * PIT reports (US-PAY-071, US-PAY-083): the monthly PIT report of a legal entity (JSON or Excel), the year-to-date
 * statement of an employment and the recalculation report of a residency change.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit")
class PitReportController {

    private static final MediaType XLSX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final PitLedgerService ledger;

    PitReportController(PitLedgerService ledger) {
        this.ledger = ledger;
    }

    @GetMapping("/reports/monthly")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public MonthlyReport monthly(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate month) {
        return ledger.monthly(legalEntityId, month);
    }

    @GetMapping("/reports/monthly/xlsx")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public ResponseEntity<byte[]> monthlyXlsx(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate month) {
        byte[] file = ledger.monthlyXlsx(legalEntityId, month);
        return ResponseEntity.ok().contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"pit-"
                        + month.toString().substring(0, 7) + ".xlsx\"")
                .body(file);
    }

    @GetMapping("/ytd")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public YtdStatement ytd(@RequestParam UUID employmentId, @RequestParam int taxYear) {
        return ledger.ytd(employmentId, taxYear);
    }

    /** US-PAY-071: residency and start default to the person's current status in People. */
    @GetMapping("/residency-recalculation")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public Recalculation residencyRecalculation(@RequestParam UUID personId, @RequestParam int taxYear,
            @RequestParam(required = false) String residency,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromMonth) {
        return ledger.residencyRecalculation(personId, taxYear, residency, fromMonth);
    }
}
