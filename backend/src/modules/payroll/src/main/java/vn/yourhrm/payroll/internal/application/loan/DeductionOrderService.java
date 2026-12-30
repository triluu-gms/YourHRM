package vn.yourhrm.payroll.internal.application.loan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.loan.DeductionStore;
import vn.yourhrm.payroll.internal.infra.loan.DeductionStore.Order;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * Deduction orders (US-PAY-091/092; BR-PAY-092/093): statutory deductions, court orders, damage compensation,
 * advances and other recurring deductions recovered from the net pay. People publishes no decision event with an
 * amount to deduct yet (IF-PAY-C-18 is not built), so C&amp;B enters the order from the decision or judgment
 * ({@code source_type} MANUAL / COURT / {@code people.DisciplinaryDecision} with its reference, P12-01). A fixed
 * amount or a percentage of the net after SI and PIT per month, optionally up to a total; damage compensation is capped
 * at the legal {@code DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT} of the net after SI and PIT {@code [verify-legal]} (the
 * order may set a lower cap, never a higher one). What a run cannot recover is carried to the next run. Data scope:
 * the employment's legal entity ({@code pay.deduction.view/update}); hidden = 404.
 */
@Service
public class DeductionOrderService {

    static final Set<String> TYPES = Set.of("STATUTORY", "COURT_ORDER", "DAMAGE_COMPENSATION", "ADVANCE", "LOAN",
            "OTHER");
    // PAY-P2C-09: people.MaterialLiabilityDecided (orders opened by the People event; C&B may also enter one)
    static final Set<String> SOURCES = Set.of("people.DisciplinaryDecision", "people.AdvanceDeductionRequested",
            "people.MaterialLiabilityDecided", "COURT", "MANUAL");

    public record OrderRequest(UUID employmentId, String orderType, String componentCode, String amountType,
            BigDecimal amount, BigDecimal pct, BigDecimal capPct, BigDecimal totalAmount, Integer priority,
            LocalDate fromMonth, LocalDate toMonth, String sourceType, UUID sourceRefId, String referenceNo,
            String note, Integer version) {
    }

    public record OrderView(Order order, List<DeductionStore.Recovery> recoveries) {
    }

    private final DeductionStore store;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;

    private final PayAccess access;

    DeductionOrderService(DeductionStore store, ProjectionStore projections, AuthorizationService authz,
            ObjectProvider<LegalParameters> legal, PayAccess access) {
        this.access = access;
        this.store = store;
        this.projections = projections;
        this.authz = authz;
        this.legal = legal;
    }

    @PayTransactional
    public OrderView create(OrderRequest r) {
        ProfileRow p = r.employmentId() == null ? null : projections.profile(r.employmentId())
                .filter(x -> can(PayrollPermissions.DEDUCTION_UPDATE, x.legalEntityId())
                        && access.employmentVisible(x.employmentId(), PayAccess.EVER)).orElse(null);
        if (p == null) {
            throw ApiException.notFound("employment", r.employmentId());
        }
        String type = upper(r.orderType());
        if (type == null || !TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-order-type", "The order type is one of " + TYPES);
        }
        String source = r.sourceType() == null ? "MANUAL" : r.sourceType().strip();
        if (!SOURCES.contains(source)) {
            throw ApiException.unprocessable("invalid-source-type", "The source is one of " + SOURCES);
        }
        Object[] c = r.componentCode() == null ? null : store.component(r.componentCode().strip()).orElse(null);
        if (c == null || !"DEDUCTION".equals(c[1]) || !"ACTIVE".equals(c[2])) {
            throw ApiException.unprocessable("invalid-deduction-component", "The component must be an active"
                    + " DEDUCTION component");
        }
        if (r.fromMonth() == null) {
            throw ApiException.unprocessable("from-month-required", "The first month is required");
        }
        LocalDate from = r.fromMonth().withDayOfMonth(1);
        LocalDate to = r.toMonth() == null ? null : r.toMonth().withDayOfMonth(1);
        Terms t = terms(type, upper(r.amountType()), r.amount(), r.pct(), r.capPct(), r.totalAmount(), from, to,
                p.legalEntityId());
        UUID id = Ids.newId();
        store.insert(new DeductionStore.NewOrder(id, p.employmentId(), p.legalEntityId(), type, (UUID) c[0],
                t.amountType(), t.amount(), t.pct(), t.capPct(), t.total(), r.priority() == null ? 1 : r.priority(),
                from, to, source, r.sourceRefId(), blank(r.referenceNo()), blank(r.note())));
        return view(store.find(id, false).orElseThrow());
    }

    /** Changes the amount, percentage, cap, total, priority, end month or note of an ACTIVE or PAUSED order. */
    @PayTransactional
    public OrderView update(UUID id, OrderRequest r) {
        Order o = admin(id, PayrollPermissions.DEDUCTION_UPDATE, true);
        if (r.version() == null || r.version() != o.version()) {
            throw ApiException.conflict("stale-version", "The deduction order was changed; reload it");
        }
        if (!"ACTIVE".equals(o.status()) && !"PAUSED".equals(o.status())) {
            throw ApiException.conflict("order-closed", "The deduction order is " + o.status());
        }
        LocalDate to = r.toMonth() == null ? null : r.toMonth().withDayOfMonth(1);
        Terms t = terms(o.orderType(), o.amountType(), r.amount(), r.pct(), r.capPct(), r.totalAmount(),
                o.fromMonth(), to, o.legalEntityId());
        if (t.total() != null && t.total().compareTo(o.recoveredAmount()) < 0) {
            throw ApiException.unprocessable("total-below-recovered", "The total is below what was already"
                    + " recovered");
        }
        store.update(id, o.version(), t.amount(), t.pct(), t.capPct(), t.total(),
                r.priority() == null ? o.priority() : r.priority(), to, r.note() == null ? o.note() : blank(r.note()));
        return view(store.find(id, false).orElseThrow());
    }

    /** PAUSE (ACTIVE → PAUSED), RESUME (PAUSED → ACTIVE) or CANCEL (→ CANCELLED; what was recovered stays). */
    @PayTransactional
    public OrderView act(UUID id, String action, Integer version) {
        Order o = admin(id, PayrollPermissions.DEDUCTION_UPDATE, true);
        if (version == null || version != o.version()) {
            throw ApiException.conflict("stale-version", "The deduction order was changed; reload it");
        }
        String next = switch (upper(action) == null ? "" : upper(action)) {
            case "PAUSE" -> "ACTIVE".equals(o.status()) ? "PAUSED" : null;
            case "RESUME" -> "PAUSED".equals(o.status()) ? "ACTIVE" : null;
            case "CANCEL" -> "ACTIVE".equals(o.status()) || "PAUSED".equals(o.status()) ? "CANCELLED" : null;
            default -> throw ApiException.unprocessable("invalid-action", "The action is PAUSE, RESUME or CANCEL");
        };
        if (next == null) {
            throw ApiException.conflict("invalid-order-status", "The deduction order is " + o.status());
        }
        store.setStatus(id, o.version(), next);
        return view(store.find(id, false).orElseThrow());
    }

    @PayTransactional(readOnly = true)
    public OrderView get(UUID id) {
        return view(admin(id, PayrollPermissions.DEDUCTION_VIEW, false));
    }

    @PayTransactional(readOnly = true)
    public List<Order> list(UUID employmentId, UUID legalEntityId, String status) {
        if (employmentId == null && legalEntityId == null) {
            throw ApiException.unprocessable("employment-or-legal-entity-required",
                    "Filter by employment or legal entity");
        }
        if (legalEntityId != null && !can(PayrollPermissions.DEDUCTION_VIEW, legalEntityId)) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        // a deduction order is timeless: hidden when the employment ever was in a confidential group (P19-01)
        return access.visible(store.list(employmentId, legalEntityId, status).stream()
                .filter(o -> can(PayrollPermissions.DEDUCTION_VIEW, o.legalEntityId())).toList(),
                Order::employmentId, o -> PayAccess.EVER);
    }

    // ============================================================================================= internals

    private record Terms(String amountType, BigDecimal amount, BigDecimal pct, BigDecimal capPct, BigDecimal total) {
    }

    private Terms terms(String type, String amountType, BigDecimal amount, BigDecimal pct, BigDecimal capPct,
            BigDecimal total, LocalDate from, LocalDate to, UUID le) {
        String at = amountType == null ? (pct != null ? "PERCENT" : "FIXED") : amountType;
        if ("FIXED".equals(at)) {
            if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 0) {
                throw ApiException.unprocessable("invalid-amount", "A FIXED order needs a whole VND amount above 0");
            }
            pct = null;
        } else if ("PERCENT".equals(at)) {
            if (pct == null || pct.signum() <= 0 || pct.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw ApiException.unprocessable("invalid-pct", "A PERCENT order needs a percentage in (0, 100]");
            }
            amount = null;
        } else {
            throw ApiException.unprocessable("invalid-amount-type", "The amount type is FIXED or PERCENT");
        }
        if (to != null && to.isBefore(from)) {
            throw ApiException.unprocessable("invalid-months", "The last month is before the first one");
        }
        if (total != null && total.signum() <= 0) {
            throw ApiException.unprocessable("invalid-total", "The total to recover is above 0");
        }
        if (capPct != null && (capPct.signum() <= 0 || capPct.compareTo(BigDecimal.valueOf(100)) > 0)) {
            throw ApiException.unprocessable("invalid-cap", "The cap is a percentage in (0, 100]");
        }
        if ("DAMAGE_COMPENSATION".equals(type)) {
            BigDecimal legalCap = legalCap(le, from);
            if (legalCap == null && capPct == null) {
                throw ApiException.unprocessable("legal-parameter-missing", "Legal parameter "
                        + PayrollLegalKeys.DEDUCTION_DAMAGE_CAP_PCT + " is not defined; give the cap");
            }
            if (legalCap != null && capPct != null && capPct.compareTo(legalCap) > 0) {
                throw ApiException.unprocessable("cap-above-legal", "The cap of a damage compensation is at most "
                        + legalCap.toPlainString() + "% of the net pay after SI and PIT");
            }
            capPct = capPct == null ? legalCap : capPct;
        }
        return new Terms(at, amount, pct, capPct, total);
    }

    private BigDecimal legalCap(UUID le, LocalDate asOf) {
        LegalParameters lp = legal.getIfAvailable();
        if (lp == null) {
            return null;
        }
        return lp.value(PayrollLegalKeys.DEDUCTION_DAMAGE_CAP_PCT, new LegalParameters.Scope(le, null), asOf)
                .map(v -> new BigDecimal(v.value().toString())).orElse(null);
    }

    private Order admin(UUID id, String permission, boolean forUpdate) {
        Order o = store.find(id, forUpdate).orElse(null);
        if (o == null || !can(permission, o.legalEntityId())
                || !access.employmentVisible(o.employmentId(), PayAccess.EVER)) {
            throw ApiException.notFound("deduction order", id);
        }
        return o;
    }

    private boolean can(String permission, UUID legalEntityId) {
        return authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId));
    }

    private OrderView view(Order o) {
        return new OrderView(o, store.recoveries(o.id()));
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
