package vn.yourhrm.people.internal.web.expense;

import java.nio.charset.StandardCharsets;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.expense.ExpenseClaimService;
import vn.yourhrm.people.internal.application.expense.ExpenseClaimService.ClaimInput;
import vn.yourhrm.people.internal.application.expense.ExpenseClaimService.ClaimView;
import vn.yourhrm.people.internal.application.expense.ExpenseClaimService.TripPrefill;
import vn.yourhrm.people.internal.application.expense.ExpenseExportService;
import vn.yourhrm.people.internal.application.expense.ExpenseExportService.BatchView;
import vn.yourhrm.people.internal.application.expense.ExpenseExportService.PendingLine;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Expense claims for HR / finance and the finance export (BR-PPL-110..113). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class ExpenseClaimController {

    record VersionRequest(Integer version) {
    }

    record ExportRequest(UUID legalEntityId, String currencyCode) {
    }

    private final ExpenseClaimService claims;
    private final ExpenseExportService exports;

    ExpenseClaimController(ExpenseClaimService claims, ExpenseExportService exports) {
        this.claims = claims;
        this.exports = exports;
    }

    @GetMapping("/expense-claims")
    @RequiresPermission(PeoplePermissions.EXPENSE_VIEW)
    public List<ClaimView> list(@RequestParam(required = false) String status) {
        return claims.list(status);
    }

    @GetMapping("/expense-claims/{id}")
    @RequiresPermission(PeoplePermissions.EXPENSE_VIEW)
    public ClaimView get(@PathVariable UUID id) {
        return claims.get(id);
    }

    @PostMapping("/expense-claims")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public ClaimView create(@RequestBody ClaimInput in) {
        return claims.create(in, false);
    }

    @PutMapping("/expense-claims/{id}")
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public ClaimView update(@PathVariable UUID id, @RequestBody ClaimInput in) {
        return claims.update(id, in, false);
    }

    @PostMapping("/expense-claims/{id}/submit")
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public ClaimView submit(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return claims.submit(id, req.version(), false);
    }

    @PostMapping("/expense-claims/{id}/cancel")
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public ClaimView cancel(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return claims.cancel(id, req.version(), false);
    }

    @GetMapping("/business-trips/{id}/expense-prefill")
    @RequiresPermission(PeoplePermissions.EXPENSE_VIEW)
    public TripPrefill prefill(@PathVariable UUID id) {
        return claims.prefill(id, false);
    }

    @GetMapping("/expense-exports/pending")
    @RequiresPermission(PeoplePermissions.EXPENSE_EXPORT)
    public List<PendingLine> pending(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) String currencyCode) {
        return exports.pending(legalEntityId, currencyCode);
    }

    @GetMapping("/expense-exports")
    @RequiresPermission(PeoplePermissions.EXPENSE_EXPORT)
    public List<BatchView> batches() {
        return exports.batches();
    }

    @PostMapping("/expense-exports")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.EXPENSE_EXPORT)
    public BatchView export(@RequestBody ExportRequest req) {
        return exports.export(req.legalEntityId(), req.currencyCode());
    }

    @GetMapping("/expense-exports/{id}/file")
    @RequiresPermission(PeoplePermissions.EXPENSE_EXPORT)
    public ResponseEntity<byte[]> file(@PathVariable UUID id) {
        BatchView b = exports.batch(id);
        byte[] body = exports.csv(id).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + b.batchNo() + ".csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8)).body(body);
    }
}
