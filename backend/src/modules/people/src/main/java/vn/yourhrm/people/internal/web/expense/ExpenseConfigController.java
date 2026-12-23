package vn.yourhrm.people.internal.web.expense;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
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
import vn.yourhrm.people.internal.application.expense.ExpenseConfigService;
import vn.yourhrm.people.internal.application.expense.ExpenseConfigService.LimitInput;
import vn.yourhrm.people.internal.application.expense.ExpenseConfigService.LimitView;
import vn.yourhrm.people.internal.application.expense.ExpenseConfigService.TypeInput;
import vn.yourhrm.people.internal.application.expense.ExpenseConfigService.TypeView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Expense types, reimbursement routes and policy limits (BR-PPL-110/112). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class ExpenseConfigController {

    private final ExpenseConfigService config;

    ExpenseConfigController(ExpenseConfigService config) {
        this.config = config;
    }

    @GetMapping("/expense-types")
    @RequiresPermission(PeoplePermissions.EXPENSE_VIEW)
    public List<TypeView> types(@RequestParam(required = false) Boolean activeOnly) {
        return config.types(activeOnly);
    }

    @PostMapping("/expense-types")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.EXPENSE_CONFIG)
    public TypeView createType(@RequestBody TypeInput in) {
        return config.createType(in);
    }

    @PutMapping("/expense-types/{id}")
    @RequiresPermission(PeoplePermissions.EXPENSE_CONFIG)
    public TypeView updateType(@PathVariable UUID id, @RequestBody TypeInput in) {
        return config.updateType(id, in);
    }

    @GetMapping("/expense-limits")
    @RequiresPermission(PeoplePermissions.EXPENSE_VIEW)
    public List<LimitView> limits(@RequestParam(required = false) UUID expenseTypeId) {
        return config.limits(expenseTypeId);
    }

    @PostMapping("/expense-limits")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.EXPENSE_CONFIG)
    public LimitView createLimit(@RequestBody LimitInput in) {
        return config.createLimit(in);
    }

    @PutMapping("/expense-limits/{id}")
    @RequiresPermission(PeoplePermissions.EXPENSE_CONFIG)
    public LimitView updateLimit(@PathVariable UUID id, @RequestBody LimitInput in) {
        return config.updateLimit(id, in);
    }

    @DeleteMapping("/expense-limits/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(PeoplePermissions.EXPENSE_CONFIG)
    public void deleteLimit(@PathVariable UUID id) {
        config.deleteLimit(id);
    }
}
