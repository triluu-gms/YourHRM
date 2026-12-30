package vn.yourhrm.payroll.internal.web.input;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.input.VariableInputService;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.BatchView;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.InputView;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.RowInput;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Variable inputs of a pay period (BR-PAY-029, US-PAY-052): the grid, manual batches, single-row changes and batch
 * rollback. The Excel import goes through Core's import engine (type {@code PAY_VARIABLE_INPUT}). Amounts in VND.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll")
class VariableInputController {

    private final VariableInputService inputs;

    VariableInputController(VariableInputService inputs) {
        this.inputs = inputs;
    }

    record BatchRequest(List<RowInput> rows) {
    }

    record ChangeRequest(BigDecimal qty, BigDecimal rate, BigDecimal amount, LocalDate effectiveDate,
            Integer version) {
    }

    record VersionRequest(Integer version) {
    }

    @GetMapping("/pay-periods/{periodId}/inputs")
    @RequiresPermission(PayrollPermissions.INPUT_VIEW)
    public List<InputView> list(@PathVariable UUID periodId, @RequestParam(required = false) UUID employmentId,
            @RequestParam(required = false) String status) {
        return inputs.list(periodId, employmentId, status);
    }

    @PostMapping("/pay-periods/{periodId}/inputs")
    @RequiresPermission(PayrollPermissions.INPUT_UPDATE)
    public ResponseEntity<BatchView> enter(@PathVariable UUID periodId, @RequestBody BatchRequest req) {
        BatchView b = inputs.enter(periodId, req.rows());
        return ResponseEntity.status(201).body(b);
    }

    @GetMapping("/pay-periods/{periodId}/input-batches")
    @RequiresPermission(PayrollPermissions.INPUT_VIEW)
    public List<BatchView> batches(@PathVariable UUID periodId) {
        return inputs.batches(periodId);
    }

    @PutMapping("/inputs/{id}")
    @RequiresPermission(PayrollPermissions.INPUT_UPDATE)
    public InputView change(@PathVariable UUID id, @RequestBody ChangeRequest req) {
        return inputs.change(id, req.qty(), req.rate(), req.amount(), req.effectiveDate(), req.version());
    }

    @DeleteMapping("/inputs/{id}")
    @RequiresPermission(PayrollPermissions.INPUT_UPDATE)
    public ResponseEntity<Void> cancel(@PathVariable UUID id, @RequestParam Integer version) {
        inputs.cancel(id, version);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/input-batches/{batchId}/rollback")
    @RequiresPermission(PayrollPermissions.INPUT_UPDATE)
    public BatchView rollBack(@PathVariable UUID batchId, @RequestBody VersionRequest req) {
        return inputs.rollBack(batchId, req.version());
    }
}
