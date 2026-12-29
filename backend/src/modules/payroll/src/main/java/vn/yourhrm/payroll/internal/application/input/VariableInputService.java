package vn.yourhrm.payroll.internal.application.input;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.input.VariableInputStore;
import vn.yourhrm.payroll.internal.infra.input.VariableInputStore.BatchRow;
import vn.yourhrm.payroll.internal.infra.input.VariableInputStore.InputRow;
import vn.yourhrm.payroll.internal.infra.input.VariableInputStore.NewInput;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.GroupRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.PeriodRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Variable inputs of a pay period (BR-PAY-028/029, US-PAY-052): bonuses, one-off allowances and deductions entered in
 * a grid or imported from Excel ({@link VariableInputImport}), in batches that can be rolled back.
 *
 * <ul>
 * <li>A row names an employment of the pay group's legal entity known to Payroll, a component that is ACTIVE with a
 * MANUAL or IMPORT version in force in the period, an amount or a quantity (x an optional rate), all at least 0, and
 * an optional date inside the period that places it in a segment.</li>
 * <li>Entering, changing and rolling back need the period OPEN (not cut off) and no row consumed by an approved run
 * (409 {@code inputs-locked}): batches are reversible until the run that uses them is approved.</li>
 * <li>Data scope: {@code pay.input.view} / {@code pay.input.update} on the pay group's legal entity; outside it the
 * period looks missing. Every change is row-audited (BR-PAY-121).</li>
 * </ul>
 */
@Service
public class VariableInputService {

    static final Set<String> RUN_TYPES = Set.of("REGULAR", "OFFCYCLE", "BONUS", "FINAL_SETTLEMENT", "CORRECTION");

    /** One row to enter; the employment by id or by employee number. */
    public record RowInput(UUID employmentId, String employeeNo, String componentCode, BigDecimal qty,
            BigDecimal rate, BigDecimal amount, LocalDate effectiveDate, String targetRunType, String sourceType) {
    }

    public record InputView(UUID id, UUID batchId, UUID employmentId, String employeeNo, String fullName,
            String componentCode, String componentName, BigDecimal qty, BigDecimal rate, BigDecimal amount,
            BigDecimal value, LocalDate effectiveDate, String targetRunType, String sourceType, String status,
            int version) {
    }

    public record BatchView(UUID id, UUID payPeriodId, String source, UUID importJobId, int rowCount, String status,
            java.time.Instant appliedAt, java.time.Instant rolledBackAt, int version, List<InputView> rows) {
    }

    /** A validated row. */
    record Valid(UUID employmentId, UUID componentId, NewInput input) {
    }

    private final VariableInputStore store;
    private final PayGroupStore groups;
    private final ProjectionStore projections;
    private final ComponentStore components;
    private final RunAccess access;

    VariableInputService(VariableInputStore store, PayGroupStore groups, ProjectionStore projections,
            ComponentStore components, RunAccess access) {
        this.access = access;
        this.store = store;
        this.groups = groups;
        this.projections = projections;
        this.components = components;
    }

    @PayTransactional(readOnly = true)
    public List<InputView> list(UUID periodId, UUID employmentId, String status) {
        readable(periodId, PayrollPermissions.INPUT_VIEW);
        return store.inputs(periodId, employmentId, status == null ? null : status.strip().toUpperCase(Locale.ROOT))
                .stream().map(VariableInputService::view).toList();
    }

    @PayTransactional(readOnly = true)
    public List<BatchView> batches(UUID periodId) {
        readable(periodId, PayrollPermissions.INPUT_VIEW);
        // One read of the period's inputs, grouped by batch, so each batch carries its rows (no query per batch).
        Map<UUID, List<InputView>> byBatch = new HashMap<>();
        for (InputRow r : store.inputs(periodId, null, null)) {
            if (r.batchId() != null) {
                byBatch.computeIfAbsent(r.batchId(), k -> new ArrayList<>()).add(view(r));
            }
        }
        return store.batches(periodId).stream()
                .map(b -> batchView(b, byBatch.getOrDefault(b.id(), List.of()))).toList();
    }

    /** A MANUAL batch of rows, all or nothing (422 names the first bad row). */
    @PayTransactional
    public BatchView enter(UUID periodId, List<RowInput> rows) {
        return enter(periodId, rows, "MANUAL", PayrollPermissions.INPUT_UPDATE);
    }

    /**
     * A batch of {@code source} (MANUAL, or API for the push of SaaS API clients, BR-PAY-029 P2) entered with
     * {@code permission} on the pay group's legal entity; all or nothing.
     */
    BatchView enter(UUID periodId, List<RowInput> rows, String source, String permission) {
        Ctx ctx = writable(periodId, permission);
        if (rows == null || rows.isEmpty()) {
            throw ApiException.unprocessable("rows-required", "At least one row is required");
        }
        List<Valid> valid = new ArrayList<>();
        Lookups lookups = new Lookups();
        for (int i = 0; i < rows.size(); i++) {
            try {
                valid.add(validate(ctx, rows.get(i), lookups));
            } catch (ApiException e) {
                throw ApiException.unprocessable(e.code(), "Row " + (i + 1) + ": " + e.getMessage(),
                        Map.of("row", i + 1));
            }
        }
        UUID batch = store.insertBatch(ctx.group.id(), periodId, source, null);
        for (Valid v : valid) {
            store.insert(batch, periodId, v.input());
        }
        store.recount(batch);
        return batchView(store.lockBatch(batch).orElseThrow());
    }

    @PayTransactional
    public InputView change(UUID id, BigDecimal qty, BigDecimal rate, BigDecimal amount, LocalDate effectiveDate,
            Integer version) {
        InputRow r = store.input(id).orElseThrow(() -> ApiException.notFound("variable input", id));
        Ctx ctx = writable(r.payPeriodId());
        checkVersion(version);
        values(qty, rate, amount);
        date(ctx.period, effectiveDate);
        if (r.batchId() != null && store.consumed(r.batchId())) {
            throw locked();
        }
        if (!store.update(id, qty, rate, amount, effectiveDate, version)) {
            throw ApiException.conflict("stale-version", "The input was changed or cancelled; reload it");
        }
        return view(store.input(id).orElseThrow());
    }

    @PayTransactional
    public void cancel(UUID id, Integer version) {
        InputRow r = store.input(id).orElseThrow(() -> ApiException.notFound("variable input", id));
        writable(r.payPeriodId());
        checkVersion(version);
        if (!store.cancel(id, version)) {
            throw ApiException.conflict("stale-version", "The input was changed or cancelled; reload it");
        }
        if (r.batchId() != null) {
            store.recount(r.batchId());
        }
    }

    /** Rolls back a whole batch (manual or imported): its rows are cancelled. */
    @PayTransactional
    public BatchView rollBack(UUID batchId, Integer version) {
        return rollBack(batchId, version, PayrollPermissions.INPUT_UPDATE);
    }

    BatchView rollBack(UUID batchId, Integer version, String permission) {
        BatchRow b = store.lockBatch(batchId).orElseThrow(() -> ApiException.notFound("input batch", batchId));
        writable(b.payPeriodId(), permission);
        checkVersion(version);
        if (version != b.version()) {
            throw ApiException.conflict("stale-version", "The batch was changed; reload it");
        }
        if (!"APPLIED".equals(b.status())) {
            throw ApiException.conflict("batch-not-applied", "Only an applied batch can be rolled back");
        }
        if (store.consumed(batchId)) {
            throw locked();
        }
        store.rollBack(batchId);
        return batchView(store.lockBatch(batchId).orElseThrow());
    }

    // ------------------------------------------------------------------------------------------ import API

    /** Validates one imported row for the period (the import's dry run and commit). */
    Valid validateForImport(UUID periodId, RowInput row) {
        return validate(writable(periodId), row, new Lookups());
    }

    /** Inserts a validated imported row into the job's batch of the period. */
    UUID insertImported(UUID periodId, UUID importJobId, Valid v) {
        Ctx ctx = writable(periodId);
        UUID batch = store.importBatch(importJobId, periodId)
                .orElseGet(() -> store.insertBatch(ctx.group.id(), periodId, "IMPORT", importJobId));
        UUID id = store.insert(batch, periodId, v.input());
        store.recount(batch);
        return id;
    }

    /** Why the import job's batches cannot be rolled back (empty = they can). */
    List<String> undoBlockers(UUID importJobId) {
        List<String> out = new ArrayList<>();
        for (UUID b : store.importBatches(importJobId)) {
            BatchRow row = store.lockBatch(b).orElseThrow();
            if (store.consumed(b)) {
                out.add("Batch " + b + " was used by an approved payroll run");
            } else if (!"OPEN".equals(groups.period(row.payPeriodId()).map(PeriodRow::status).orElse("OPEN"))) {
                out.add("The pay period of batch " + b + " is cut off");
            }
        }
        return out;
    }

    void undoImport(UUID importJobId) {
        for (UUID b : store.importBatches(importJobId)) {
            if ("APPLIED".equals(store.lockBatch(b).map(BatchRow::status).orElse(""))) {
                store.rollBack(b);
            }
        }
    }

    /** The open period of a pay group (by code) whose month is {@code month}. */
    Optional<PeriodRow> periodOf(String payGroupCode, LocalDate month) {
        return groups.groups(null, null).stream().filter(g -> g.spec().code().equalsIgnoreCase(payGroupCode))
                .findFirst().flatMap(g -> groups.groupPeriods(g.id()).stream()
                        .filter(p -> p.periodMonth().equals(month.withDayOfMonth(1))).findFirst());
    }

    // ------------------------------------------------------------------------------------------ rules

    private record Ctx(PeriodRow period, GroupRow group) {
    }

    /** Components by code with the method of their version in force in the period (loaded once). */
    private final class Lookups {
        Map<String, Optional<UUID>> components = new HashMap<>();
    }

    private Valid validate(Ctx ctx, RowInput r, Lookups lookups) {
        if (r == null) {
            throw ApiException.unprocessable("row-required", "The row is empty");
        }
        UUID le = ctx.group.spec().legalEntityId();
        UUID emp = r.employmentId();
        if (emp == null && r.employeeNo() != null) {
            emp = projections.employmentByNumber(le, r.employeeNo()).orElse(null);
        }
        if (emp == null) {
            throw ApiException.unprocessable("employment-not-found", "The employee is not known to Payroll in the"
                    + " pay group's legal entity");
        }
        UUID employment = emp;
        var profile = projections.profile(employment).filter(p -> le.equals(p.legalEntityId())
                && !"CANCELLED".equals(p.status()))
                .orElseThrow(() -> ApiException.unprocessable("employment-not-found", "The employee is not known to"
                        + " Payroll in the pay group's legal entity"));
        String code = r.componentCode() == null ? null : r.componentCode().strip().toUpperCase(Locale.ROOT);
        UUID component = code == null ? null : lookups.components.computeIfAbsent(code,
                c -> variableComponent(c, ctx.period)).orElse(null);
        if (component == null) {
            throw ApiException.unprocessable("component-not-variable", "Component " + code + " is not an ACTIVE"
                    + " MANUAL or IMPORT component in force in the period");
        }
        values(r.qty(), r.rate(), r.amount());
        date(ctx.period, r.effectiveDate());
        String runType = r.targetRunType() == null ? "REGULAR" : r.targetRunType().strip().toUpperCase(Locale.ROOT);
        if (!RUN_TYPES.contains(runType)) {
            throw ApiException.unprocessable("invalid-run-type", "The target run type is one of " + RUN_TYPES);
        }
        String source = r.sourceType() == null ? "MANUAL" : r.sourceType().strip().toUpperCase(Locale.ROOT);
        return new Valid(profile.employmentId(), component, new NewInput(profile.employmentId(), component,
                r.qty(), r.rate(), r.amount(), r.effectiveDate(), runType, source));
    }

    private Optional<UUID> variableComponent(String code, PeriodRow period) {
        EffectivePeriod window = EffectivePeriod.ofInclusive(period.periodStart(), period.periodEnd());
        return components.components(null, "ACTIVE").stream().filter(c -> c.data().code().equals(code))
                .filter(c -> !c.data().contractAllowance())
                .filter(c -> components.activeVersions(c.id()).stream()
                        .filter(v -> v.spec().period().overlaps(window))
                        .anyMatch(v -> v.spec().calc().method() == CalcMethod.MANUAL
                                || v.spec().calc().method() == CalcMethod.IMPORT))
                .map(ComponentStore.ComponentRow::id).findFirst();
    }

    private static void values(BigDecimal qty, BigDecimal rate, BigDecimal amount) {
        if (amount == null && qty == null) {
            throw ApiException.unprocessable("amount-or-quantity", "An amount or a quantity is required");
        }
        for (BigDecimal v : new BigDecimal[] {qty, rate, amount}) {
            if (v != null && (v.signum() < 0 || v.scale() > 4 || v.precision() - v.scale() > 15)) {
                throw ApiException.unprocessable("invalid-value", "Amounts, quantities and rates are 0 or more,"
                        + " with at most 4 decimals");
            }
        }
    }

    private static void date(PeriodRow p, LocalDate d) {
        if (d != null && (d.isBefore(p.periodStart()) || d.isAfter(p.periodEnd()))) {
            throw ApiException.unprocessable("date-outside-period", "The date must be inside the pay period "
                    + p.periodStart() + " - " + p.periodEnd());
        }
    }

    private static void checkVersion(Integer version) {
        if (version == null) {
            throw ApiException.unprocessable("version-required", "The version you edited is required");
        }
    }

    private Ctx readable(UUID periodId, String permission) {
        PeriodRow p = groups.period(periodId).orElseThrow(() -> ApiException.notFound("pay period", periodId));
        GroupRow g = groups.group(p.payGroupId()).orElseThrow(() -> ApiException.notFound("pay period", periodId));
        // the period's pay group decides: a confidential group's inputs are for its named users (BR-PAY-120)
        if (!access.can(permission, g.spec().legalEntityId(), g.id())) {
            throw ApiException.notFound("pay period", periodId);
        }
        return new Ctx(p, g);
    }

    private Ctx writable(UUID periodId) {
        return writable(periodId, PayrollPermissions.INPUT_UPDATE);
    }

    private Ctx writable(UUID periodId, String permission) {
        Ctx ctx = readable(periodId, permission);
        if (!"OPEN".equals(ctx.period.status())) {
            throw locked();
        }
        return ctx;
    }

    private static ApiException locked() {
        return ApiException.conflict("inputs-locked", "The period's inputs are locked: the period is cut off or an"
                + " approved payroll run used them");
    }

    /** The batch {@code batchId} with its rows, read with {@code permission} on the pay group's legal entity. */
    Optional<BatchView> batch(UUID batchId, String permission) {
        return store.lockBatch(batchId).map(b -> {
            readable(b.payPeriodId(), permission);
            return batchView(b);
        });
    }

    private BatchView batchView(BatchRow b) {
        return batchView(b, store.batchInputs(b.id()).stream().map(VariableInputService::view).toList());
    }

    private static BatchView batchView(BatchRow b, List<InputView> rows) {
        return new BatchView(b.id(), b.payPeriodId(), b.source(), b.importJobId(), b.rowCount(), b.status(),
                b.appliedAt(), b.rolledBackAt(), b.version(), rows);
    }

    static InputView view(InputRow r) {
        BigDecimal value = r.amount() != null ? r.amount()
                : r.qty() == null ? null : r.qty().multiply(r.rate() == null ? BigDecimal.ONE : r.rate());
        return new InputView(r.id(), r.batchId(), r.employmentId(), r.employeeNo(), r.fullName(), r.componentCode(),
                r.componentName(), r.qty(), r.rate(), r.amount(), value, r.effectiveDate(), r.targetRunType(),
                r.sourceType(), r.status(), r.version());
    }
}
