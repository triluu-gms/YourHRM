package vn.yourhrm.payroll.internal.web.netscope;

import java.net.URI;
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
import vn.yourhrm.payroll.internal.application.netscope.NetScopeService;
import vn.yourhrm.payroll.internal.application.netscope.NetScopeService.RuleInput;
import vn.yourhrm.payroll.internal.application.netscope.NetScopeService.RuleView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Net scope rules of NET employees (BR-PAY-021): which components the agreed net guarantees besides the base salary,
 * per pay group ({@code payGroupId}) or tenant-wide (null). {@code validTo} exclusive. Without a rule the fixed
 * Phase 1 scope applies.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/net-scope-rules")
class NetScopeRuleController {

    record RuleRequest(UUID payGroupId, List<String> componentCodes, String note, LocalDate validFrom,
            LocalDate validTo, Integer version) {

        RuleInput toInput() {
            return new RuleInput(payGroupId, componentCodes, note, validFrom, validTo);
        }
    }

    private final NetScopeService service;

    NetScopeRuleController(NetScopeService service) {
        this.service = service;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public List<RuleView> list() {
        return service.list();
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ResponseEntity<RuleView> create(@RequestBody RuleRequest req) {
        RuleView v = service.create(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/net-scope-rules/" + v.id())).body(v);
    }

    @PutMapping("/{id}")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public RuleView update(@PathVariable UUID id, @RequestBody RuleRequest req) {
        if (req.version() == null) {
            throw ApiException.unprocessable("version-required", "The version read is required to change it");
        }
        return service.update(id, req.toInput(), req.version());
    }

    @DeleteMapping("/{id}")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ResponseEntity<Void> delete(@PathVariable UUID id, @RequestParam int version) {
        service.delete(id, version);
        return ResponseEntity.noContent().build();
    }
}
