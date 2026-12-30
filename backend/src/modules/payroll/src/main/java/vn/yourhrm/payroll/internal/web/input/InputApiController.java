package vn.yourhrm.payroll.internal.web.input;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.input.InputApiService;
import vn.yourhrm.payroll.internal.application.input.InputApiService.Receipt;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.RowInput;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Public API v1 of Payroll for variable inputs (BR-PAY-029 Phase 2) under {@code /api/v1/payroll/public/v1}: SaaS
 * API clients push a batch of rows for a pay period, idempotent by their {@code batchId}; read it back and roll it
 * back by the same key. 201 for a new batch, 200 for a replay. The contract of these records is kept stable.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/public/v1")
class InputApiController {

    private final InputApiService api;

    InputApiController(InputApiService api) {
        this.api = api;
    }

    record PushRequest(@Size(max = 128) String batchId, @NotNull @Size(max = 5000) List<RowInput> rows) {
    }

    @PostMapping("/pay-periods/{periodId}/variable-inputs")
    @RequiresPermission(PayrollPermissions.INPUT_API)
    public ResponseEntity<Receipt> push(@PathVariable UUID periodId, @Valid @RequestBody PushRequest req) {
        Receipt r = api.push(periodId, req.batchId(), req.rows());
        return ResponseEntity.status(r.replayed() ? 200 : 201).body(r);
    }

    @GetMapping("/variable-input-batches/{batchId}")
    @RequiresPermission(PayrollPermissions.INPUT_API)
    public Receipt status(@PathVariable String batchId) {
        return api.status(batchId);
    }

    @PostMapping("/variable-input-batches/{batchId}/rollback")
    @RequiresPermission(PayrollPermissions.INPUT_API)
    public Receipt rollBack(@PathVariable String batchId) {
        return api.rollBack(batchId);
    }
}
