package vn.yourhrm.payroll.internal.application.paygroup;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.LegalEntityBankAccounts;
import vn.yourhrm.core.api.LegalEntityBankAccounts.BankAccount;
import vn.yourhrm.core.api.WorkflowDefinitions;
import vn.yourhrm.core.api.WorkflowDefinitions.Definition;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.PayrollProcessTypes;
import vn.yourhrm.payroll.internal.domain.paygroup.PayGroupSpec;
import vn.yourhrm.payroll.internal.domain.paygroup.StdDayMethod;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupAccessStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.GroupRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Pay groups (BR-PAY-008, US-PAY-018): one legal entity each (BR-PAY-081), monthly in Phase 1, a period start day
 * (non-calendar cut-off such as 26-25), optional attendance and OT cut-off days, the pay date, the T&amp;A close and
 * approval deadline offsets, the standard-day method (BR-PAY-009, US-PAY-020), the payer account (a
 * {@code core.legal_entity_bank_account}), the approval flow and the payslip template. Payroll is the single owner
 * (R2-02 §5 #5b, #25).
 *
 * <ul>
 * <li>The code never changes. Once a calendar is published the structure (legal entity, frequency, period start day)
 * is locked (409 {@code pay-group-structure-locked}): published periods would overlap or leave gaps.</li>
 * <li>Changing other settings recomputes the DRAFT calendars and the OPEN periods of published calendars not yet used
 * by a payroll run, and republishes them ({@code pay.PayCalendarPublished}).</li>
 * <li>Once a calendar is published, the standard-day method only changes through {@link #changeStdDayMethod} with an
 * effective date (US-PAY-020: effective-dated; earlier periods keep theirs).</li>
 * </ul>
 * The payer account and the approval flow are soft references into Core, checked when they are set or changed (and
 * the account again when the legal entity changes), 422 otherwise:
 * <ul>
 * <li>the payer account must exist, belong to the group's legal entity, be ACTIVE and have the purpose SALARY or
 * GENERAL ({@code payer-bank-account-not-found | -other-legal-entity | -inactive | -purpose});</li>
 * <li>the approval flow must be a workflow definition of {@code pay.RUN_APPROVAL}, ACTIVE with a published version
 * that has not ended ({@code approval-flow-not-found | approval-flow-wrong-process-type | approval-flow-not-usable}).
 * </li>
 * </ul>
 * A later deactivation in Core does not touch the saved group; the payroll run checks again when it uses them.
 * Data scope: the group's legal entity. Every change is row-audited (BR-PAY-121).
 */
@Service
public class PayGroupService {

    public record PayGroupView(UUID id, String code, String nameVi, String nameEn, UUID legalEntityId,
            String frequency, int periodStartDay, Integer attendanceCutoffDay, Integer otCutoffDay, int payDay,
            int payDayMonthOffset, int attCloseOffsetWd, int approvalOffsetWd, String stdDayMethod,
            BigDecimal stdDayValue, UUID payerBankAccountId, String approvalFlowCode, String payslipTemplateCode,
            boolean confidential, String status, int version, boolean structureLocked) {
    }

    /** A saved group plus the calendar years republished because of the change. */
    public record SaveResult(PayGroupView group, List<Integer> republishedYears) {
    }

    /** A method change: the group and the periods that took the new method. */
    public record MethodChangeResult(PayGroupView group, LocalDate effectiveFrom, List<UUID> periodIds) {
    }

    private final PayGroupStore store;
    private final PayCalendarService calendars;
    private final AuthorizationService authz;
    private final LegalEntityBankAccounts bankAccounts;
    private final WorkflowDefinitions workflows;
    private final PayGroupAccessStore access;

    public PayGroupService(PayGroupStore store, PayCalendarService calendars, AuthorizationService authz,
            LegalEntityBankAccounts bankAccounts, WorkflowDefinitions workflows, PayGroupAccessStore access) {
        this.access = access;
        this.store = store;
        this.calendars = calendars;
        this.authz = authz;
        this.bankAccounts = bankAccounts;
        this.workflows = workflows;
    }

    @PayTransactional(readOnly = true)
    public List<PayGroupView> list(UUID legalEntityId, String status) {
        Map<UUID, Boolean> visible = new HashMap<>();
        return store.groups(legalEntityId, status == null ? null : status.strip().toUpperCase(java.util.Locale.ROOT))
                .stream()
                .filter(g -> visible.computeIfAbsent(g.spec().legalEntityId(),
                        le -> authz.can(PayrollPermissions.PAYGROUP_VIEW, new AuthorizationTarget.LegalEntity(le))))
                .map(this::view).toList();
    }

    @PayTransactional(readOnly = true)
    public PayGroupView get(UUID id) {
        GroupRow g = store.group(id).orElseThrow(() -> ApiException.notFound("pay group", id));
        if (!authz.can(PayrollPermissions.PAYGROUP_VIEW, new AuthorizationTarget.LegalEntity(g.spec()
                .legalEntityId()))) {
            throw ApiException.notFound("pay group", id);
        }
        return view(g);
    }

    @PayTransactional
    public PayGroupView create(PayGroupSpec.Input in) {
        PayGroupSpec spec = PayGroupSpec.of(in);
        checkScope(spec.legalEntityId());
        checkConfidential(spec, null);
        checkReferences(spec, null);
        UUID id = store.insertGroup(spec);
        nameCurrentUser(id, spec, null);
        return view(store.group(id).orElseThrow());
    }

    /**
     * Replaces every setting but the code ({@code status} ACTIVE / INACTIVE, null keeps it); {@code version} is the
     * optimistic lock.
     */
    @PayTransactional
    public SaveResult update(UUID id, PayGroupSpec.Input in, String status, Integer version) {
        GroupRow current = store.lockGroup(id).orElseThrow(() -> ApiException.notFound("pay group", id));
        checkScope(current.spec().legalEntityId());
        checkVersion(current, version);
        if (in.code() != null && !in.code().strip().equalsIgnoreCase(current.spec().code())) {
            throw ApiException.unprocessable("pay-group-code-immutable", "The pay group code never changes");
        }
        PayGroupSpec spec = PayGroupSpec.of(withCode(in, current.spec().code()));
        checkScope(spec.legalEntityId());
        String st = status == null ? current.status() : status.strip().toUpperCase(java.util.Locale.ROOT);
        if (!"ACTIVE".equals(st) && !"INACTIVE".equals(st)) {
            throw ApiException.unprocessable("invalid-status", "The status is ACTIVE or INACTIVE");
        }
        checkConfidential(spec, current.spec());
        checkReferences(spec, current.spec());
        boolean published = store.hasPublishedCalendar(id);
        if (published && !spec.sameStructure(current.spec())) {
            throw ApiException.conflict("pay-group-structure-locked", "The legal entity, frequency and period start"
                    + " day cannot change once a calendar is published");
        }
        boolean methodChanged = spec.stdDayMethod() != current.spec().stdDayMethod()
                || !Objects.equals(spec.stdDayValue(), current.spec().stdDayValue());
        if (published && methodChanged) {
            throw ApiException.conflict("std-day-method-needs-effective-date", "Once a calendar is published the"
                    + " standard-day method changes from a date: use the std-day-method change");
        }
        store.updateGroup(id, spec, st, current.version());
        nameCurrentUser(id, spec, current.spec());
        GroupRow saved = store.group(id).orElseThrow();
        List<Integer> republished = calendars.applyGroupChange(saved);
        return new SaveResult(view(saved), republished);
    }

    /**
     * US-PAY-020: the method (and value) applies to every period starting on or after {@code effectiveFrom}, and to
     * the calendars generated later. Each such period must be OPEN and unused by a payroll run.
     */
    @PayTransactional
    public MethodChangeResult changeStdDayMethod(UUID id, String method, BigDecimal value, LocalDate effectiveFrom,
            Integer version) {
        if (effectiveFrom == null) {
            throw ApiException.unprocessable("effective-from-required", "The date the method applies from is"
                    + " required");
        }
        GroupRow current = store.lockGroup(id).orElseThrow(() -> ApiException.notFound("pay group", id));
        checkScope(current.spec().legalEntityId());
        checkVersion(current, version);
        StdDayMethod m = StdDayMethod.parse(method);
        BigDecimal v = m.value(value);
        PayGroupSpec s = current.spec();
        PayGroupSpec spec = new PayGroupSpec(s.code(), s.nameVi(), s.nameEn(), s.legalEntityId(), s.frequency(),
                s.periodStartDay(), s.attendanceCutoffDay(), s.otCutoffDay(), s.payDay(), s.payDayMonthOffset(),
                s.attCloseOffsetWd(), s.approvalOffsetWd(), m, v, s.payerBankAccountId(), s.approvalFlowCode(),
                s.payslipTemplateCode(), s.confidential());
        store.updateGroup(id, spec, current.status(), current.version());
        GroupRow saved = store.group(id).orElseThrow();
        List<UUID> periods = calendars.applyMethodChange(saved, effectiveFrom);
        return new MethodChangeResult(view(saved), effectiveFrom, periods);
    }

    private static PayGroupSpec.Input withCode(PayGroupSpec.Input in, String code) {
        return new PayGroupSpec.Input(code, in.nameVi(), in.nameEn(), in.legalEntityId(), in.frequency(),
                in.periodStartDay(), in.attendanceCutoffDay(), in.otCutoffDay(), in.payDay(), in.payDayMonthOffset(),
                in.attCloseOffsetWd(), in.approvalOffsetWd(), in.stdDayMethod(), in.stdDayValue(),
                in.payerBankAccountId(), in.approvalFlowCode(), in.payslipTemplateCode(), in.confidential());
    }

    /** The Core references that are new or changed against {@code before} (null on create). */
    private void checkReferences(PayGroupSpec spec, PayGroupSpec before) {
        UUID account = spec.payerBankAccountId();
        if (account != null && (before == null || !account.equals(before.payerBankAccountId())
                || !spec.legalEntityId().equals(before.legalEntityId()))) {
            BankAccount a = bankAccounts.find(account).orElseThrow(() -> ApiException.unprocessable(
                    "payer-bank-account-not-found", "The payer account is not a bank account of a legal entity"));
            if (!a.legalEntityId().equals(spec.legalEntityId())) {
                throw ApiException.unprocessable("payer-bank-account-other-legal-entity",
                        "The payer account belongs to another legal entity");
            }
            if (!a.active()) {
                throw ApiException.unprocessable("payer-bank-account-inactive", "The payer account is inactive");
            }
            if (!LegalEntityBankAccounts.SALARY.equals(a.purpose())
                    && !LegalEntityBankAccounts.GENERAL.equals(a.purpose())) {
                throw ApiException.unprocessable("payer-bank-account-purpose",
                        "The payer account must be a salary or general account, not " + a.purpose());
            }
        }
        String flow = spec.approvalFlowCode();
        if (flow != null && (before == null || !flow.equals(before.approvalFlowCode()))) {
            Definition d = workflows.find(flow).orElseThrow(() -> ApiException.unprocessable(
                    "approval-flow-not-found", "There is no workflow definition " + flow));
            if (!PayrollProcessTypes.RUN_APPROVAL.equals(d.processTypeCode())) {
                throw ApiException.unprocessable("approval-flow-wrong-process-type", "Workflow definition " + flow
                        + " approves " + d.processTypeCode() + ", not " + PayrollProcessTypes.RUN_APPROVAL);
            }
            if (!d.usable()) {
                throw ApiException.unprocessable("approval-flow-not-usable", "Workflow definition " + flow
                        + " is inactive or has no published version in force");
            }
        }
    }

    private static void checkVersion(GroupRow g, Integer version) {
        if (version == null) {
            throw ApiException.unprocessable("version-required", "The version you edited is required");
        }
        if (version != g.version()) {
            throw ApiException.conflict("stale-version", "The pay group was changed by someone else; reload it");
        }
    }

    /**
     * US-PAY-109 (BR-PAY-120): only a holder of {@code pay.paygroup.confidential} on the legal entity marks a group
     * confidential or lifts the mark.
     */
    private void checkConfidential(PayGroupSpec spec, PayGroupSpec before) {
        boolean was = before != null && before.confidential();
        if (spec.confidential() != was && !authz.can(PayrollPermissions.PAYGROUP_CONFIDENTIAL,
                new AuthorizationTarget.LegalEntity(spec.legalEntityId()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Marking a pay group confidential needs "
                    + PayrollPermissions.PAYGROUP_CONFIDENTIAL);
        }
    }

    /** The user who marks a group confidential becomes its first named user, so the group is never orphaned. */
    private void nameCurrentUser(UUID id, PayGroupSpec spec, PayGroupSpec before) {
        UUID user = TenantContext.current().userAccountId();
        if (spec.confidential() && (before == null || !before.confidential()) && user != null) {
            access.add(id, user, null);
        }
    }

    private void checkScope(UUID legalEntityId) {
        if (!authz.can(PayrollPermissions.PAYGROUP_UPDATE, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "out-of-scope",
                    "The legal entity is outside your data scope");
        }
    }

    private PayGroupView view(GroupRow g) {
        PayGroupSpec s = g.spec();
        return new PayGroupView(g.id(), s.code(), s.nameVi(), s.nameEn(), s.legalEntityId(), s.frequency(),
                s.periodStartDay(), s.attendanceCutoffDay(), s.otCutoffDay(), s.payDay(), s.payDayMonthOffset(),
                s.attCloseOffsetWd(), s.approvalOffsetWd(), s.stdDayMethod().name(), s.stdDayValue(),
                s.payerBankAccountId(), s.approvalFlowCode(), s.payslipTemplateCode(), s.confidential(), g.status(),
                g.version(), store.hasPublishedCalendar(g.id()));
    }
}
