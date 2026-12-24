package vn.yourhrm.payroll.internal.application.payment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.domain.bankfile.PaymentPlanner;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.payment.PaymentStore;
import vn.yourhrm.payroll.internal.infra.payment.PaymentStore.CashRow;
import vn.yourhrm.payroll.internal.infra.payment.PaymentStore.Method;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * How employees are paid (BR-PAY-111, Dev4 pay-p2): TRANSFER (default, no row needed), CASH (all in cash) or MIXED (a
 * cash part, a fixed VND amount or a % of the net, the rest by transfer over the People salary accounts and their
 * split). Effective-dated, one ACTIVE method per employment at any date. The bank file generation reads the method
 * on the payment date ({@link #cashRules}); the cash parts form the run's cash pay list, marked paid one by one with
 * the voucher number. Scope: the employment's legal entity ({@code pay.paymentmethod.view/update}); hidden = 404.
 */
@Service
public class PaymentMethodService {

    static final Set<String> METHODS = Set.of("TRANSFER", "CASH", "MIXED");

    public record MethodRequest(UUID employmentId, String method, String cashType, BigDecimal cashValue,
            LocalDate validFrom, LocalDate validTo, String reason) {
    }

    public record EndRequest(LocalDate validTo, Integer version) {
    }

    public record CashPaidRequest(String receiptNo, Integer version) {
    }

    private final PaymentStore store;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final PayAccess access;
    private final RunAccess runs;

    PaymentMethodService(PaymentStore store, ProjectionStore projections, AuthorizationService authz,
            PayAccess access, RunAccess runs) {
        this.store = store;
        this.projections = projections;
        this.authz = authz;
        this.access = access;
        this.runs = runs;
    }

    @PayTransactional
    public Method create(MethodRequest r) {
        ProjectionStore.ProfileRow p = r.employmentId() == null ? null : projections.profile(r.employmentId())
                .filter(x -> can(PayrollPermissions.PAYMENT_METHOD_UPDATE, x.legalEntityId())
                        && access.employmentVisible(x.employmentId(), PayAccess.EVER)).orElse(null);
        if (p == null) {
            throw ApiException.notFound("employment", r.employmentId());
        }
        String method = upper(r.method());
        if (method == null || !METHODS.contains(method)) {
            throw ApiException.unprocessable("invalid-payment-method", "The method is one of " + METHODS);
        }
        String cashType = null;
        BigDecimal cashValue = null;
        if ("MIXED".equals(method)) {
            cashType = upper(r.cashType());
            cashValue = r.cashValue();
            if (!"FIXED".equals(cashType) && !"PERCENT".equals(cashType)) {
                throw ApiException.unprocessable("invalid-cash-type", "The cash part is FIXED or PERCENT");
            }
            if (cashValue == null || cashValue.signum() <= 0
                    || "PERCENT".equals(cashType) && cashValue.compareTo(BigDecimal.valueOf(100)) >= 0
                    || "FIXED".equals(cashType) && cashValue.stripTrailingZeros().scale() > 0) {
                throw ApiException.unprocessable("invalid-cash-value", "The cash part is a whole VND amount above 0"
                        + " or a percentage in (0, 100)");
            }
        }
        if (r.validFrom() == null || r.validTo() != null && !r.validTo().isAfter(r.validFrom())) {
            throw ApiException.unprocessable("invalid-validity", "The start date is required and before the end date");
        }
        UUID id = store.insertMethod(p.employmentId(), p.legalEntityId(), method, cashType, cashValue, r.validFrom(),
                r.validTo(), blank(r.reason()));
        return store.method(id).orElseThrow();
    }

    /** Ends the method on {@code validTo} (exclusive); without a date it is cancelled. */
    @PayTransactional
    public Method end(UUID id, EndRequest r) {
        Method m = visible(id, PayrollPermissions.PAYMENT_METHOD_UPDATE);
        if (r == null || r.version() == null) {
            throw ApiException.unprocessable("version-required", "The version you edited is required");
        }
        if (r.validTo() != null && !r.validTo().isAfter(m.validFrom())) {
            throw ApiException.unprocessable("invalid-validity", "The end date is after the start date");
        }
        if (!store.endMethod(id, r.version(), r.validTo(), r.validTo() == null ? "CANCELLED" : "ACTIVE")) {
            throw ApiException.conflict("stale-version", "The payment method was changed; reload it");
        }
        return store.method(id).orElseThrow();
    }

    @PayTransactional(readOnly = true)
    public List<Method> list(UUID legalEntityId, UUID employmentId) {
        if (legalEntityId == null && employmentId == null) {
            throw ApiException.unprocessable("employment-or-legal-entity-required",
                    "Filter by employment or legal entity");
        }
        if (legalEntityId != null && !can(PayrollPermissions.PAYMENT_METHOD_VIEW, legalEntityId)) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        return access.visible(store.methods(legalEntityId, employmentId).stream()
                .filter(m -> can(PayrollPermissions.PAYMENT_METHOD_VIEW, m.legalEntityId())).toList(),
                Method::employmentId, m -> PayAccess.EVER);
    }

    /** The cash rule of each employment on the payment date, for the bank file generation (no user check). */
    public Map<UUID, PaymentPlanner.Cash> cashRules(Collection<UUID> employmentIds, LocalDate date) {
        return store.methodsOn(employmentIds, date).values().stream()
                .filter(m -> !"TRANSFER".equals(m.method()))
                .collect(Collectors.toMap(Method::employmentId, m -> "CASH".equals(m.method())
                        ? new PaymentPlanner.Cash("ALL", null) : new PaymentPlanner.Cash(m.cashType(), m.cashValue())));
    }

    // ============================================================================================ cash list

    @PayTransactional(readOnly = true)
    public List<CashRow> cash(UUID runId) {
        runs.visible(runId, PayrollPermissions.PAYMENT_METHOD_VIEW, false);
        return store.cash(runId, true);
    }

    @PayTransactional
    public CashRow markPaid(UUID cashId, CashPaidRequest r) {
        CashRow c = store.cashRow(cashId, true).orElseThrow(() -> ApiException.notFound("cash payment", cashId));
        try {
            runs.visible(c.runId(), PayrollPermissions.PAYMENT_METHOD_UPDATE, false);
        } catch (ApiException e) {
            throw ApiException.notFound("cash payment", cashId);
        }
        if (!"PENDING".equals(c.status())) {
            throw ApiException.conflict("cash-not-pending", "The cash payment is " + c.status());
        }
        if (r == null || r.version() == null || !store.markCashPaid(cashId, r.version(), blank(r.receiptNo()))) {
            throw ApiException.conflict("stale-version", "The cash payment was changed; reload it");
        }
        return store.cashRow(cashId, false).orElseThrow();
    }

    // ============================================================================================ helpers

    private Method visible(UUID id, String permission) {
        Method m = store.method(id).orElse(null);
        if (m == null || !can(permission, m.legalEntityId())
                || !access.employmentVisible(m.employmentId(), PayAccess.EVER)) {
            throw ApiException.notFound("payment method", id);
        }
        return m;
    }

    private boolean can(String permission, UUID legalEntityId) {
        return authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId));
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
