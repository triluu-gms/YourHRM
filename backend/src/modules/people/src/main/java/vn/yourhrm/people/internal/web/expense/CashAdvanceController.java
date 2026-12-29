package vn.yourhrm.people.internal.web.expense;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.expense.CashAdvanceService;
import vn.yourhrm.people.internal.application.expense.CashAdvanceService.AdvanceInput;
import vn.yourhrm.people.internal.application.expense.CashAdvanceService.AdvanceView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Cash advances for HR / finance (BR-PPL-111/112). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people/cash-advances")
class CashAdvanceController {

    record VersionRequest(Integer version) {
    }

    record PayRequest(LocalDate paidDate, String reference, Integer version) {
    }

    record ReturnRequest(BigDecimal amount, Integer version) {
    }

    private final CashAdvanceService advances;

    CashAdvanceController(CashAdvanceService advances) {
        this.advances = advances;
    }

    @GetMapping
    @RequiresPermission(PeoplePermissions.EXPENSE_VIEW)
    public List<AdvanceView> list(@RequestParam(required = false) String status,
            @RequestParam(required = false) Boolean overdue) {
        return advances.list(status, overdue);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PeoplePermissions.EXPENSE_VIEW)
    public AdvanceView get(@PathVariable UUID id) {
        return advances.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public AdvanceView create(@RequestBody AdvanceInput in) {
        return advances.create(in, false);
    }

    @PostMapping("/{id}/submit")
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public AdvanceView submit(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return advances.submit(id, req.version(), false);
    }

    @PostMapping("/{id}/cancel")
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public AdvanceView cancel(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return advances.cancel(id, req.version(), false);
    }

    @PostMapping("/{id}/pay")
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public AdvanceView pay(@PathVariable UUID id, @RequestBody PayRequest req) {
        return advances.pay(id, req.paidDate(), req.reference(), req.version());
    }

    @PostMapping("/{id}/return")
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public AdvanceView recordReturn(@PathVariable UUID id, @RequestBody ReturnRequest req) {
        return advances.recordReturn(id, req.amount(), req.version());
    }

    @PostMapping("/{id}/request-deduction")
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public AdvanceView requestDeduction(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return advances.requestDeduction(id, req.version());
    }

    @PostMapping("/overdue/request-deductions")
    @RequiresPermission(PeoplePermissions.EXPENSE_UPDATE)
    public List<AdvanceView> requestOverdueDeductions() {
        return advances.requestOverdueDeductions();
    }
}
