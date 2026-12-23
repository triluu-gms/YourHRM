package vn.yourhrm.payroll.internal.web.bonus;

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
import vn.yourhrm.payroll.internal.application.bonus.BonusRuleService;
import vn.yourhrm.payroll.internal.application.bonus.BonusRuleService.ApplyResult;
import vn.yourhrm.payroll.internal.application.bonus.BonusRuleService.ComputeRequest;
import vn.yourhrm.payroll.internal.application.bonus.BonusRuleService.RuleRequest;
import vn.yourhrm.payroll.internal.application.bonus.BonusRuleService.Summary;
import vn.yourhrm.payroll.internal.infra.bonus.BonusStore.RuleRow;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * 13th-month / Tết bonus rules and their eligibility lists (BR-PAY-070/077 P2, R2-14): configure, compute the list of a
 * bonus year, apply it as BONUS variable inputs of a pay period (paid by the BONUS run).
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/bonus-rules")
class BonusRuleController {

    record ApplyBody(int year, UUID legalEntityId, UUID payPeriodId) {
    }

    private final BonusRuleService rules;

    BonusRuleController(BonusRuleService rules) {
        this.rules = rules;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.BONUS_RULE_VIEW)
    public List<RuleRow> list() {
        return rules.rules();
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.BONUS_RULE_VIEW)
    public RuleRow get(@PathVariable UUID id) {
        return rules.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.BONUS_RULE_UPDATE)
    public RuleRow create(@RequestBody RuleRequest body) {
        return rules.create(body);
    }

    @PutMapping("/{id}")
    @RequiresPermission(PayrollPermissions.BONUS_RULE_UPDATE)
    public RuleRow update(@PathVariable UUID id, @RequestBody RuleRequest body) {
        return rules.update(id, body);
    }

    @PostMapping("/{id}/eligibility")
    @RequiresPermission(PayrollPermissions.BONUS_RULE_UPDATE)
    public Summary compute(@PathVariable UUID id, @RequestBody ComputeRequest body) {
        return rules.compute(id, body);
    }

    @GetMapping("/{id}/eligibility")
    @RequiresPermission(PayrollPermissions.BONUS_RULE_VIEW)
    public Summary eligibility(@PathVariable UUID id, @RequestParam int year,
            @RequestParam(required = false) UUID legalEntityId) {
        return rules.eligibility(id, year, legalEntityId);
    }

    @PostMapping("/{id}/apply")
    @RequiresPermission(PayrollPermissions.BONUS_RULE_UPDATE)
    public ApplyResult apply(@PathVariable UUID id, @RequestBody ApplyBody body) {
        return rules.apply(id, body.year(), body.legalEntityId(), body.payPeriodId());
    }
}
