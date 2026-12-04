package vn.yourhrm.payroll.internal.application.run;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupAccessStore.HiddenSpan;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupAccessStore;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The confidential-pay-group gate for per-employee pay data outside a run (US-PAY-109, BR-PAY-120, decision P19-01).
 * {@link RunAccess} covers everything read through a run; this covers the rest (retro, settlements, SI and PIT ledgers,
 * loans, deduction orders, opening balances, variable inputs, pay group assignments, documents).
 *
 * <p>An employment is <em>hidden</em> from the current user for a period when one of its ACTIVE pay group assignments
 * overlapping that period is to a confidential group of which the user is not a named user. A record of a period
 * (a month, a tax year, a settlement) is checked against that period; a timeless record (a loan, a deduction order, an
 * SI history row, a commitment) against the whole assignment history ({@link #EVER}): once an executive, always
 * hidden. ESS / SELF paths never call this: the employee always sees their own data. Hidden single reads are 404,
 * hidden rows are left out of lists, and a statutory or bank file that would contain a hidden employee is refused
 * with 403 {@code confidential-pay-group} (P19-02).
 *
 * <p>Costs one query (the user's hidden groups, usually none, in which case nothing else runs) plus one batched
 * assignment query per list.
 */
@Component
public class PayAccess {

    /** A period, {@code from} inclusive, {@code to} exclusive; {@code null} ends are open. */
    public record Window(LocalDate from, LocalDate to) {

        public static Window month(LocalDate anyDay) {
            LocalDate m = anyDay.withDayOfMonth(1);
            return new Window(m, m.plusMonths(1));
        }

        public static Window year(int year) {
            return new Window(LocalDate.of(year, 1, 1), LocalDate.of(year + 1, 1, 1));
        }

        /** {@code from} .. {@code toInclusive} (either may be null). */
        public static Window between(LocalDate from, LocalDate toInclusive) {
            return new Window(from, toInclusive == null ? null : toInclusive.plusDays(1));
        }

        boolean overlaps(LocalDate validFrom, LocalDate validTo) {
            return (to == null || validFrom.isBefore(to)) && (validTo == null || from == null || validTo.isAfter(from));
        }
    }

    /** Any period: the whole assignment history (timeless records). */
    public static final Window EVER = new Window(null, null);

    /** The hidden assignments of a set of employments, for the current user. */
    public static final class Hidden {

        static final Hidden NONE = new Hidden(Map.of());

        private final Map<UUID, List<HiddenSpan>> spans;

        Hidden(Map<UUID, List<HiddenSpan>> spans) {
            this.spans = spans;
        }

        /** Whether any of the employments is hidden in some period. */
        public boolean any() {
            return !spans.isEmpty();
        }

        public boolean hides(UUID employmentId, Window w) {
            if (employmentId == null) {
                return false;
            }
            for (HiddenSpan s : spans.getOrDefault(employmentId, List.of())) {
                if (w.overlaps(s.validFrom(), s.validTo())) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final List<String> SELF_PERMISSIONS = List.of(PayrollPermissions.PAYSLIP_SELF,
            PayrollPermissions.PIT_SELF, PayrollPermissions.LOAN_SELF);

    private final PayGroupAccessStore store;
    private final AuthorizationService authz;
    private final BusinessClock clock;

    PayAccess(PayGroupAccessStore store, AuthorizationService authz, BusinessClock clock) {
        this.store = store;
        this.authz = authz;
        this.clock = clock;
    }

    /** The hidden assignments of the employments for the current user (one or two queries). */
    public Hidden hidden(Collection<UUID> employmentIds) {
        if (employmentIds == null || employmentIds.isEmpty()) {
            return Hidden.NONE;
        }
        List<UUID> groups = store.hiddenGroups(TenantContext.current().userAccountId());
        if (groups.isEmpty()) {
            return Hidden.NONE;
        }
        List<UUID> ids = employmentIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        Map<UUID, List<HiddenSpan>> out = new HashMap<>();
        for (HiddenSpan s : store.spans(groups, ids)) {
            out.computeIfAbsent(s.employmentId(), k -> new ArrayList<>()).add(s);
        }
        return out.isEmpty() ? Hidden.NONE : new Hidden(out);
    }

    /** Whether the current user may see the data of the pay group (not confidential, or a named user). */
    public boolean groupVisible(UUID payGroupId) {
        return payGroupId == null || store.visible(payGroupId, TenantContext.current().userAccountId());
    }

    /** Whether the current user may see the employment's pay data of the period. */
    public boolean employmentVisible(UUID employmentId, Window w) {
        return employmentId == null || !hidden(List.of(employmentId)).hides(employmentId, w);
    }

    /** {@code permission} on the legal entity and the employment visible in the period. */
    public boolean canEmployee(String permission, UUID legalEntityId, UUID employmentId, Window w) {
        return authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))
                && employmentVisible(employmentId, w);
    }

    /** The rows whose employment the current user may see in the row's period (one batch lookup). */
    public <T> List<T> visible(List<T> rows, Function<T, UUID> employment, Function<T, Window> window) {
        if (rows.isEmpty()) {
            return rows;
        }
        Hidden h = hidden(rows.stream().map(employment).toList());
        if (!h.any()) {
            return rows;
        }
        return rows.stream().filter(r -> !h.hides(employment.apply(r), window.apply(r))).toList();
    }

    /** A predicate for stream filtering over rows already loaded. */
    public <T> Predicate<T> visibleFilter(List<T> rows, Function<T, UUID> employment, Function<T, Window> window) {
        Hidden h = hidden(rows.stream().map(employment).toList());
        return r -> !h.hides(employment.apply(r), window.apply(r));
    }

    /**
     * Whether the employment is the current user's own: one of their self-service grants (granted with SELF scope)
     * names it. The employee always sees their own pay data and documents, confidential group or not.
     */
    public boolean ownEmployment(UUID employmentId) {
        LocalDate today = clock.today();
        for (String p : SELF_PERMISSIONS) {
            if (authz.scopeFor(p, today).employmentIds().contains(employmentId)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The document owner target (Core's {@code DocumentOwnerResolver}) of an employee's record of the period: empty,
     * so Core refuses the document, when the employment is hidden from the current user and is not their own (P19-03).
     */
    public Optional<AuthorizationTarget> documentTarget(AuthorizationTarget.Employee target, Window w) {
        if (employmentVisible(target.employmentId(), w) || ownEmployment(target.employmentId())) {
            return Optional.of(target);
        }
        return Optional.empty();
    }

    /** The same for a record that carries its pay group (payslip, print batch): the group decides (P16-03). */
    public Optional<AuthorizationTarget> documentTarget(AuthorizationTarget target, UUID employmentId,
            UUID payGroupId) {
        if (payGroupId == null || store.visible(payGroupId, TenantContext.current().userAccountId())
                || (employmentId != null && ownEmployment(employmentId))) {
            return Optional.of(target);
        }
        return Optional.empty();
    }

    /**
     * Files (statutory declarations, bank files, certificates) are produced and downloaded only by a user who may see
     * every employee in them (P19-02): otherwise 403 {@code confidential-pay-group}.
     */
    public <T> void requireAll(List<T> rows, Function<T, UUID> employment, Function<T, Window> window, String what) {
        Hidden h = hidden(rows.stream().map(employment).toList());
        if (h.any() && rows.stream().anyMatch(r -> h.hides(employment.apply(r), window.apply(r)))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "confidential-pay-group", "The " + what
                    + " includes employees of a confidential pay group you are not named on");
        }
    }
}
