package vn.yourhrm.saas.internal.web.billing;

import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;

import java.time.LocalDate;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.billing.CatalogueService;
import vn.yourhrm.saas.internal.application.billing.CatalogueService.BookInput;
import vn.yourhrm.saas.internal.application.billing.CatalogueService.BookView;
import vn.yourhrm.saas.internal.application.billing.CatalogueService.EntryInput;
import vn.yourhrm.saas.internal.application.billing.CatalogueService.MigrationInput;
import vn.yourhrm.saas.internal.application.billing.CatalogueService.MigrationResult;
import vn.yourhrm.saas.internal.application.billing.CatalogueService.PlanInput;
import vn.yourhrm.saas.internal.application.billing.CatalogueService.PlanView;
import vn.yourhrm.saas.internal.application.billing.CatalogueService.PromoInput;
import vn.yourhrm.saas.internal.application.billing.CatalogueService.VersionInput;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.PriceBook;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.PromoCode;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.Redemption;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** The commercial catalogue of the back-office: plans and versions (BR-SAAS-006), price books and promotion codes (010). */
@RestController
@RequestMapping("/api/v1/platform/billing/catalogue")
class PlatformCatalogueController {

    record EndDate(LocalDate validTo) {
    }

    record Active(boolean active) {
    }

    record Redeem(String code, LocalDate day) {
    }

    private final CatalogueService catalogue;

    PlatformCatalogueController(CatalogueService catalogue) {
        this.catalogue = catalogue;
    }

    @GetMapping("/plans")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public List<PlanView> plans() {
        return BillingOperatorCall.call(catalogue::plans);
    }

    @PostMapping("/plans")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public PlanView createPlan(@RequestBody PlanInput body) {
        return BillingOperatorCall.call(() -> catalogue.createPlan(body));
    }

    @PutMapping("/plans/{planId}")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public PlanView updatePlan(@PathVariable UUID planId, @RequestBody PlanInput body) {
        return BillingOperatorCall.call(() -> catalogue.updatePlan(planId, body));
    }

    @PostMapping("/plans/{planId}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public PlanView draftVersion(@PathVariable UUID planId, @RequestBody(required = false) VersionInput body) {
        return BillingOperatorCall.call(() -> catalogue.draftVersion(planId, body));
    }

    @PutMapping("/plan-versions/{versionId}")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public PlanView updateDraft(@PathVariable UUID versionId, @RequestBody VersionInput body) {
        return BillingOperatorCall.call(() -> catalogue.updateDraft(versionId, body));
    }

    @DeleteMapping("/plan-versions/{versionId}")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public PlanView deleteDraft(@PathVariable UUID versionId) {
        return BillingOperatorCall.call(() -> catalogue.deleteDraft(versionId));
    }

    @PostMapping("/plan-versions/{versionId}/publish")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public PlanView publish(@PathVariable UUID versionId) {
        return BillingOperatorCall.call(() -> catalogue.publish(versionId));
    }

    @PostMapping("/plan-versions/{versionId}/retire")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public PlanView retire(@PathVariable UUID versionId, @RequestBody(required = false) EndDate body) {
        return BillingOperatorCall.call(() -> catalogue.retire(versionId, body == null ? null : body.validTo()));
    }

    @PostMapping("/plan-versions/{versionId}/migrate")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public List<MigrationResult> migrate(@PathVariable UUID versionId, @RequestBody MigrationInput body) {
        return BillingOperatorCall.call(() -> catalogue.migrate(versionId, body));
    }

    @GetMapping("/price-books")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public List<PriceBook> books() {
        return BillingOperatorCall.call(catalogue::books);
    }

    @PostMapping("/price-books")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public BookView createBook(@RequestBody BookInput body) {
        return BillingOperatorCall.call(() -> catalogue.createBook(body));
    }

    @GetMapping("/price-books/{bookId}")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public BookView book(@PathVariable UUID bookId) {
        return BillingOperatorCall.call(() -> catalogue.book(bookId));
    }

    @PutMapping("/price-books/{bookId}")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public BookView updateBook(@PathVariable UUID bookId, @RequestBody BookInput body) {
        return BillingOperatorCall.call(() -> catalogue.updateBook(bookId, body));
    }

    @PostMapping("/price-books/{bookId}/entries")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public BookView putEntry(@PathVariable UUID bookId, @RequestBody EntryInput body) {
        return BillingOperatorCall.call(() -> catalogue.putEntry(bookId, body));
    }

    @DeleteMapping("/price-books/{bookId}/entries/{entryId}")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public BookView deleteEntry(@PathVariable UUID bookId, @PathVariable UUID entryId) {
        return BillingOperatorCall.call(() -> catalogue.deleteEntry(bookId, entryId));
    }

    @PostMapping("/price-books/{bookId}/publish")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public BookView publishBook(@PathVariable UUID bookId) {
        return BillingOperatorCall.call(() -> catalogue.publishBook(bookId));
    }

    @PostMapping("/price-books/{bookId}/retire")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public BookView retireBook(@PathVariable UUID bookId, @RequestBody(required = false) EndDate body) {
        return BillingOperatorCall.call(() -> catalogue.retireBook(bookId, body == null ? null : body.validTo()));
    }

    @GetMapping("/promo-codes")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public List<PromoCode> promoCodes() {
        return BillingOperatorCall.call(catalogue::promoCodes);
    }

    @PostMapping("/promo-codes")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public PromoCode createPromoCode(@RequestBody PromoInput body) {
        return BillingOperatorCall.call(() -> catalogue.createPromoCode(body));
    }

    @PostMapping("/promo-codes/{code}/active")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public PromoCode setActive(@PathVariable String code, @RequestBody Active body) {
        return BillingOperatorCall.call(() -> catalogue.setPromoActive(code, body.active()));
    }

    @GetMapping("/tenants/{tenantId}/promotions")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public List<Redemption> redemptions(@PathVariable UUID tenantId) {
        return BillingOperatorCall.call(() -> catalogue.redemptions(tenantId));
    }

    @PostMapping("/tenants/{tenantId}/promotions")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public Redemption redeem(@PathVariable UUID tenantId, @RequestBody Redeem body) {
        return BillingOperatorCall.call(() -> catalogue.redeemAsOperator(tenantId, body.code(), body.day()));
    }
}
