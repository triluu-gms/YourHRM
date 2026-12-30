package vn.yourhrm.people.internal.web.expense;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.expense.BusinessTripProjection.TripView;
import vn.yourhrm.people.internal.application.expense.CashAdvanceService;
import vn.yourhrm.people.internal.application.expense.CashAdvanceService.AdvanceInput;
import vn.yourhrm.people.internal.application.expense.CashAdvanceService.AdvanceView;
import vn.yourhrm.people.internal.application.expense.ExpenseClaimService;
import vn.yourhrm.people.internal.application.expense.ExpenseClaimService.ClaimInput;
import vn.yourhrm.people.internal.application.expense.ExpenseClaimService.ClaimView;
import vn.yourhrm.people.internal.application.expense.ExpenseClaimService.TripPrefill;
import vn.yourhrm.people.internal.application.expense.ExpenseConfigService;
import vn.yourhrm.people.internal.application.expense.ExpenseConfigService.TypeView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** My expenses (ESS, SELF scope): cash advances, expense claims and my approved business trips (BR-PPL-111/113). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people/me")
class EssExpenseController {

    record VersionRequest(Integer version) {
    }

    private final CashAdvanceService advances;
    private final ExpenseClaimService claims;
    private final ExpenseConfigService config;

    EssExpenseController(CashAdvanceService advances, ExpenseClaimService claims, ExpenseConfigService config) {
        this.advances = advances;
        this.claims = claims;
        this.config = config;
    }

    @GetMapping("/expense-types")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<TypeView> types() {
        return config.types(true);
    }

    @GetMapping("/business-trips")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<TripView> trips() {
        return claims.myTrips();
    }

    @GetMapping("/business-trips/{id}/expense-prefill")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public TripPrefill prefill(@PathVariable UUID id) {
        return claims.prefill(id, true);
    }

    @GetMapping("/cash-advances")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<AdvanceView> advances() {
        return advances.mine();
    }

    @GetMapping("/cash-advances/{id}")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public AdvanceView advance(@PathVariable UUID id) {
        return advances.myAdvance(id);
    }

    @PostMapping("/cash-advances")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public AdvanceView createAdvance(@RequestBody AdvanceInput in) {
        return advances.create(in, true);
    }

    @PostMapping("/cash-advances/{id}/submit")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public AdvanceView submitAdvance(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return advances.submit(id, req.version(), true);
    }

    @PostMapping("/cash-advances/{id}/cancel")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public AdvanceView cancelAdvance(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return advances.cancel(id, req.version(), true);
    }

    @GetMapping("/expense-claims")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<ClaimView> claims() {
        return claims.mine();
    }

    @GetMapping("/expense-claims/{id}")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public ClaimView claim(@PathVariable UUID id) {
        return claims.myClaim(id);
    }

    @PostMapping("/expense-claims")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ClaimView createClaim(@RequestBody ClaimInput in) {
        return claims.create(in, true);
    }

    @PutMapping("/expense-claims/{id}")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ClaimView updateClaim(@PathVariable UUID id, @RequestBody ClaimInput in) {
        return claims.update(id, in, true);
    }

    @PostMapping("/expense-claims/{id}/submit")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ClaimView submitClaim(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return claims.submit(id, req.version(), true);
    }

    @PostMapping("/expense-claims/{id}/cancel")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ClaimView cancelClaim(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return claims.cancel(id, req.version(), true);
    }
}
