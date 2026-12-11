package vn.yourhrm.payroll.internal.web.loan;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.loan.DeductionOrderService;
import vn.yourhrm.payroll.internal.application.loan.DeductionOrderService.OrderRequest;
import vn.yourhrm.payroll.internal.application.loan.DeductionOrderService.OrderView;
import vn.yourhrm.payroll.internal.infra.loan.DeductionStore.Order;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Deduction orders (US-PAY-091/092): court orders, damage compensation and other deductions from the net pay. */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/deduction-orders")
class DeductionOrderController {

    private final DeductionOrderService orders;

    DeductionOrderController(DeductionOrderService orders) {
        this.orders = orders;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.DEDUCTION_VIEW)
    public List<Order> list(@RequestParam(required = false) UUID employmentId,
            @RequestParam(required = false) UUID legalEntityId, @RequestParam(required = false) String status) {
        return orders.list(employmentId, legalEntityId, status);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.DEDUCTION_VIEW)
    public OrderView get(@PathVariable UUID id) {
        return orders.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.DEDUCTION_UPDATE)
    public OrderView create(@RequestBody OrderRequest r) {
        return orders.create(r);
    }

    @PutMapping("/{id}")
    @RequiresPermission(PayrollPermissions.DEDUCTION_UPDATE)
    public OrderView update(@PathVariable UUID id, @RequestBody OrderRequest r) {
        return orders.update(id, r);
    }

    /** {@code action} = PAUSE, RESUME or CANCEL. */
    @PostMapping("/{id}/{action}")
    @RequiresPermission(PayrollPermissions.DEDUCTION_UPDATE)
    public OrderView act(@PathVariable UUID id, @PathVariable String action, @RequestParam Integer version) {
        return orders.act(id, action, version);
    }
}
