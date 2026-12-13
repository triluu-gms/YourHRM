package vn.yourhrm.payroll.internal.application.run;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.core.api.OrgStructureLabels;
import vn.yourhrm.core.api.OrgStructureLabels.Label;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.PayMasking;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.run.RunRegisterStore;
import vn.yourhrm.payroll.internal.infra.run.RunRegisterStore.Amount;
import vn.yourhrm.payroll.internal.infra.run.RunRegisterStore.Column;
import vn.yourhrm.payroll.internal.infra.run.RunRegisterStore.Employee;
import vn.yourhrm.payroll.internal.infra.run.RunRegisterStore.PreviousRun;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The payroll register of a run and its variance report for the reviewers and the file of the run (BR-PAY-075,
 * US-PAY-035):
 * <ul>
 * <li><b>Register</b>: one row per employee with the chosen component columns (default: every component of the run in
 * line order) and the run totals, the summaries by legal entity, org unit (department) and cost centre, and the
 * signature block (prepared / checked / approved with the dates the system knows: created, submitted, approved).</li>
 * <li><b>Variance</b>: against the previous approved run (APPROVED, PAID or CLOSED) of the same pay group and run type,
 * per employee (gross, net; joiners and leavers) and per employee × component; a change is flagged when it exceeds
 * the threshold (% of the previous amount; default the run exception setting {@code variancePct}), or when the
 * employee or component is new or gone.</li>
 * </ul>
 * Same gate as the run screens: {@code pay.run.view} on the run's legal entity and its pay group visible
 * ({@link RunAccess}, else 404). A register without amounts is pointless, so a caller whose mask level hides pay
 * (US-PAY-110) gets 403 {@code pay-masked}; every read is recorded as a sensitive read.
 */
@Service
public class RunRegisterService {

    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** The amounts of a register row or summary. */
    public record Amounts(BigDecimal gross, BigDecimal taxable, BigDecimal siEmployee, BigDecimal siEmployer,
            BigDecimal pit, BigDecimal deductions, BigDecimal net, BigDecimal employerCost) {

        static final Amounts ZERO = new Amounts(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);

        Amounts plus(Amounts o) {
            return new Amounts(gross.add(o.gross), taxable.add(o.taxable), siEmployee.add(o.siEmployee),
                    siEmployer.add(o.siEmployer), pit.add(o.pit), deductions.add(o.deductions), net.add(o.net),
                    employerCost.add(o.employerCost));
        }
    }

    public record RegisterColumn(String code, String name, String type) {
    }

    public record RegisterRow(UUID employmentId, String employeeNo, String fullName, UUID legalEntityId,
            UUID orgUnitId, String orgUnitCode, String orgUnitName, UUID costCentreId, String costCentreCode,
            String costCentreName, String status, String payBasis, Map<String, BigDecimal> components,
            Amounts amounts) {
    }

    /** One group of a summary: {@code dimension} LEGAL_ENTITY, ORG_UNIT or COST_CENTRE; id null = not set. */
    public record SummaryRow(String dimension, UUID id, String code, String name, int headcount,
            Map<String, BigDecimal> components, Amounts amounts) {
    }

    /** One line of the signature block: PREPARED, CHECKED or APPROVED, with the date the system knows. */
    public record Signature(String role, Instant at) {
    }

    public record Register(UUID runId, String runNo, String runType, String status, LocalDate periodMonth,
            UUID legalEntityId, String legalEntityName, UUID payGroupId, String payGroupCode, String payGroupName,
            List<RegisterColumn> columns, List<RegisterRow> rows, SummaryRow total, List<SummaryRow> byLegalEntity,
            List<SummaryRow> byOrgUnit, List<SummaryRow> byCostCentre, List<Signature> signatures) {
    }

    /** The previous run compared with. */
    public record BaseRun(UUID id, String runNo, LocalDate periodMonth, String status) {
    }

    /** {@code change}: NEW (joiner), LEFT (in the previous run only), CHANGED or UNCHANGED (net). */
    public record VarianceEmployee(UUID employmentId, String employeeNo, String fullName, String change,
            BigDecimal previousGross, BigDecimal currentGross, BigDecimal previousNet, BigDecimal currentNet,
            BigDecimal deltaNet, BigDecimal deltaNetPct, boolean flagged) {
    }

    /** {@code change}: NEW (component not in the previous run), REMOVED or CHANGED; only lines that differ. */
    public record VarianceLine(UUID employmentId, String employeeNo, String fullName, String componentCode,
            String componentName, BigDecimal previous, BigDecimal current, BigDecimal delta, BigDecimal deltaPct,
            String change, boolean flagged) {
    }

    public record Variance(UUID runId, String runNo, LocalDate periodMonth, BaseRun previous,
            BigDecimal thresholdPct, int flaggedEmployees, int flaggedLines, List<VarianceEmployee> employees,
            List<VarianceLine> lines) {
    }

    private final RunAccess access;
    private final RunRegisterStore store;
    private final PayGroupStore groups;
    private final PayMasking masking;
    private final RunSettings settings;
    private final ObjectProvider<OrgStructureLabels> labels;
    private final ObjectProvider<LegalEntityProfiles> profiles;

    RunRegisterService(RunAccess access, RunRegisterStore store, PayGroupStore groups, PayMasking masking,
            RunSettings settings, ObjectProvider<OrgStructureLabels> labels,
            ObjectProvider<LegalEntityProfiles> profiles) {
        this.access = access;
        this.store = store;
        this.groups = groups;
        this.masking = masking;
        this.settings = settings;
        this.labels = labels;
        this.profiles = profiles;
    }

    // ================================================================================================ register

    /** The register of a run; {@code components} = the component columns to show (null/empty = all, in order). */
    @PayTransactional(readOnly = true)
    public Register register(UUID runId, List<String> components) {
        RunRow run = readable(runId);
        List<Employee> employees = store.employees(runId);
        Map<UUID, Map<String, BigDecimal>> amounts = byEmployee(store.amounts(runId, run.periodMonth()));
        List<RegisterColumn> columns = columns(store.components(List.of(runId), List.of(run.periodMonth())),
                components);
        Set<UUID> orgIds = ids(employees, Employee::orgUnitId);
        Set<UUID> ccIds = ids(employees, Employee::costCentreId);
        OrgStructureLabels l = labels.getIfAvailable();
        Map<UUID, Label> orgUnits = l == null ? Map.of() : l.orgUnits(orgIds, periodEnd(run.periodMonth()));
        Map<UUID, Label> costCentres = l == null ? Map.of() : l.costCentres(ccIds);
        Map<UUID, String> leNames = new HashMap<>();

        List<RegisterRow> rows = new ArrayList<>();
        for (Employee e : employees) {
            Map<String, BigDecimal> mine = amounts.getOrDefault(e.employmentId(), Map.of());
            Map<String, BigDecimal> cols = new LinkedHashMap<>();
            for (RegisterColumn c : columns) {
                cols.put(c.code(), mine.getOrDefault(c.code(), BigDecimal.ZERO));
            }
            Optional<Label> ou = Optional.ofNullable(e.orgUnitId()).map(orgUnits::get);
            Optional<Label> cc = Optional.ofNullable(e.costCentreId()).map(costCentres::get);
            rows.add(new RegisterRow(e.employmentId(), e.employeeNo(), e.fullName(), e.legalEntityId(),
                    e.orgUnitId(), ou.map(Label::code).orElse(null), ou.map(Label::name).orElse(null),
                    e.costCentreId(), cc.map(Label::code).orElse(null), cc.map(Label::name).orElse(null), e.status(),
                    e.payBasis(), cols, amounts(e)));
        }
        String leName = leNames.computeIfAbsent(run.legalEntityId(), id -> legalEntityName(id, run.periodMonth()));
        SummaryRow total = summarise("TOTAL", rows, r -> null, columns).getFirst();
        List<SummaryRow> byLe = summarise("LEGAL_ENTITY", rows, RegisterRow::legalEntityId, columns).stream()
                .map(s -> withLabel(s, null, s.id() == null ? null
                        : leNames.computeIfAbsent(s.id(), id -> legalEntityName(id, run.periodMonth()))))
                .toList();
        List<SummaryRow> byOu = summarise("ORG_UNIT", rows, RegisterRow::orgUnitId, columns).stream()
                .map(s -> label(s, orgUnits)).toList();
        List<SummaryRow> byCc = summarise("COST_CENTRE", rows, RegisterRow::costCentreId, columns).stream()
                .map(s -> label(s, costCentres)).toList();
        var group = run.payGroupId() == null ? null : groups.group(run.payGroupId()).orElse(null);
        List<Signature> signatures = List.of(new Signature("PREPARED", run.createdAt()),
                new Signature("CHECKED", run.submittedAt()), new Signature("APPROVED", run.approvedAt()));
        masking.recordRead(PayrollPermissions.RUN_VIEW, "payroll_run", runId, run.legalEntityId());
        return new Register(run.id(), run.runNo(), run.runType(), run.status(), run.periodMonth(),
                run.legalEntityId(), leName, run.payGroupId(), group == null ? null : group.spec().code(),
                group == null ? null : group.spec().nameVi(), columns, rows, total, byLe, byOu, byCc, signatures);
    }

    /** The register as an Excel workbook (register with signature block, summaries). */
    @PayTransactional(readOnly = true)
    public byte[] registerXlsx(UUID runId, List<String> components, String lang) {
        return RunRegisterWorkbook.register(register(runId, components), lang);
    }

    // ================================================================================================ variance

    /** The variance report against the previous approved run; {@code thresholdPct} null = the run setting. */
    @PayTransactional(readOnly = true)
    public Variance variance(UUID runId, BigDecimal thresholdPct) {
        RunRow run = readable(runId);
        if (thresholdPct != null && thresholdPct.signum() < 0) {
            throw ApiException.unprocessable("invalid-threshold", "The threshold must not be negative");
        }
        BigDecimal threshold = thresholdPct != null ? thresholdPct
                : Objects.requireNonNullElse(settings.thresholds(run.legalEntityId(), run.periodMonth()).variancePct(),
                        BigDecimal.ZERO);
        Optional<PreviousRun> prev = run.payGroupId() == null ? Optional.empty()
                : store.previous(run.payGroupId(), run.runType(), run.periodMonth(), run.id());
        masking.recordRead(PayrollPermissions.RUN_VIEW, "payroll_run", runId, run.legalEntityId());
        if (prev.isEmpty()) {
            return new Variance(run.id(), run.runNo(), run.periodMonth(), null, threshold, 0, 0, List.of(),
                    List.of());
        }
        PreviousRun p = prev.get();
        Map<UUID, Employee> cur = index(store.employees(run.id()));
        Map<UUID, Employee> old = index(store.employees(p.id()));
        Map<UUID, Map<String, BigDecimal>> curAmounts = byEmployee(store.amounts(run.id(), run.periodMonth()));
        Map<UUID, Map<String, BigDecimal>> oldAmounts = byEmployee(store.amounts(p.id(), p.periodMonth()));
        Map<String, String> names = new HashMap<>();
        List<String> order = new ArrayList<>();
        for (Column c : store.components(List.of(run.id(), p.id()), List.of(run.periodMonth(), p.periodMonth()))) {
            names.put(c.code(), c.name());
            order.add(c.code());
        }

        Set<UUID> all = new LinkedHashSet<>(cur.keySet());
        all.addAll(old.keySet());
        List<VarianceEmployee> employees = new ArrayList<>();
        List<VarianceLine> lines = new ArrayList<>();
        for (UUID emp : all) {
            Employee c = cur.get(emp);
            Employee o = old.get(emp);
            Employee who = c != null ? c : o;
            BigDecimal pn = o == null ? null : o.net();
            BigDecimal cn = c == null ? null : c.net();
            String change = o == null ? "NEW" : c == null ? "LEFT"
                    : pn.compareTo(cn) == 0 ? "UNCHANGED" : "CHANGED";
            BigDecimal dNet = nz(cn).subtract(nz(pn));
            BigDecimal pct = pct(dNet, pn);
            boolean flagged = o == null || c == null || exceeds(dNet, pn, threshold);
            employees.add(new VarianceEmployee(emp, who.employeeNo(), who.fullName(), change,
                    o == null ? null : o.gross(), c == null ? null : c.gross(), pn, cn, dNet, pct, flagged));

            Map<String, BigDecimal> ca = curAmounts.getOrDefault(emp, Map.of());
            Map<String, BigDecimal> oa = oldAmounts.getOrDefault(emp, Map.of());
            for (String code : order) {
                if (!ca.containsKey(code) && !oa.containsKey(code)) {
                    continue;
                }
                BigDecimal pv = oa.get(code);
                BigDecimal cv = ca.get(code);
                BigDecimal d = nz(cv).subtract(nz(pv));
                if (d.signum() == 0) {
                    continue;
                }
                String lc = pv == null || pv.signum() == 0 ? "NEW" : cv == null || cv.signum() == 0 ? "REMOVED"
                        : "CHANGED";
                boolean lf = !"CHANGED".equals(lc) || exceeds(d, pv, threshold);
                lines.add(new VarianceLine(emp, who.employeeNo(), who.fullName(), code, names.get(code), pv, cv, d,
                        pct(d, pv), lc, lf));
            }
        }
        employees.sort(Comparator.comparing((VarianceEmployee v) -> v.employeeNo() == null ? "" : v.employeeNo())
                .thenComparing(v -> v.employmentId().toString()));
        Map<UUID, Integer> rank = new HashMap<>();
        for (int i = 0; i < employees.size(); i++) {
            rank.put(employees.get(i).employmentId(), i);
        }
        Map<String, Integer> codeRank = new HashMap<>();
        for (int i = 0; i < order.size(); i++) {
            codeRank.put(order.get(i), i);
        }
        lines.sort(Comparator.comparing((VarianceLine v) -> rank.get(v.employmentId()))
                .thenComparing(v -> codeRank.get(v.componentCode())));
        return new Variance(run.id(), run.runNo(), run.periodMonth(),
                new BaseRun(p.id(), p.runNo(), p.periodMonth(), p.status()), threshold,
                (int) employees.stream().filter(VarianceEmployee::flagged).count(),
                (int) lines.stream().filter(VarianceLine::flagged).count(), employees, lines);
    }

    /** The variance report as an Excel workbook. */
    @PayTransactional(readOnly = true)
    public byte[] varianceXlsx(UUID runId, BigDecimal thresholdPct, String lang) {
        return RunRegisterWorkbook.variance(variance(runId, thresholdPct), lang);
    }

    // ================================================================================================ helpers

    private RunRow readable(UUID runId) {
        RunRow run = access.visible(runId, PayrollPermissions.RUN_VIEW, false);
        if (!masking.amountsVisible(PayrollPermissions.RUN_VIEW)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "pay-masked",
                    "Your access to payroll hides pay amounts: the register cannot be exported");
        }
        return run;
    }

    static boolean exceeds(BigDecimal delta, BigDecimal previous, BigDecimal thresholdPct) {
        if (previous == null || previous.signum() == 0) {
            return delta.signum() != 0;
        }
        return delta.abs().multiply(HUNDRED).compareTo(previous.abs().multiply(thresholdPct)) > 0;
    }

    static BigDecimal pct(BigDecimal delta, BigDecimal previous) {
        if (previous == null || previous.signum() == 0) {
            return null;
        }
        return delta.multiply(HUNDRED).divide(previous.abs(), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static Amounts amounts(Employee e) {
        return new Amounts(nz(e.gross()), nz(e.taxable()), nz(e.siEmployee()), nz(e.siEmployer()), nz(e.pit()),
                nz(e.deductions()), nz(e.net()), nz(e.employerCost()));
    }

    private static Map<UUID, Employee> index(List<Employee> employees) {
        Map<UUID, Employee> out = new LinkedHashMap<>();
        employees.forEach(e -> out.put(e.employmentId(), e));
        return out;
    }

    private static Map<UUID, Map<String, BigDecimal>> byEmployee(List<Amount> amounts) {
        Map<UUID, Map<String, BigDecimal>> out = new HashMap<>();
        for (Amount a : amounts) {
            out.computeIfAbsent(a.employmentId(), k -> new HashMap<>()).merge(a.componentCode(), a.amount(),
                    BigDecimal::add);
        }
        return out;
    }

    private static <T> Set<UUID> ids(Collection<T> rows, Function<T, UUID> id) {
        Set<UUID> out = new LinkedHashSet<>();
        rows.forEach(r -> {
            UUID v = id.apply(r);
            if (v != null) {
                out.add(v);
            }
        });
        return out;
    }

    /** The columns of the run, or the chosen codes in the chosen order (unknown codes ignored). */
    static List<RegisterColumn> columns(List<Column> ofRun, List<String> chosen) {
        List<RegisterColumn> all = ofRun.stream().map(c -> new RegisterColumn(c.code(), c.name(), c.type())).toList();
        if (chosen == null || chosen.stream().allMatch(s -> s == null || s.isBlank())) {
            return all;
        }
        Map<String, RegisterColumn> byCode = new LinkedHashMap<>();
        all.forEach(c -> byCode.put(c.code(), c));
        List<RegisterColumn> out = new ArrayList<>();
        for (String code : new LinkedHashSet<>(chosen)) {
            RegisterColumn c = code == null ? null : byCode.get(code.trim());
            if (c != null) {
                out.add(c);
            }
        }
        return out;
    }

    /** Groups the rows by {@code key} (null key last), in order of first appearance. */
    static List<SummaryRow> summarise(String dimension, List<RegisterRow> rows, Function<RegisterRow, UUID> key,
            List<RegisterColumn> columns) {
        Map<Optional<UUID>, List<RegisterRow>> groups = new LinkedHashMap<>();
        for (RegisterRow r : rows) {
            groups.computeIfAbsent(Optional.ofNullable(key.apply(r)), k -> new ArrayList<>()).add(r);
        }
        if (groups.isEmpty()) {
            groups.put(Optional.empty(), List.of());
        }
        List<SummaryRow> out = new ArrayList<>();
        groups.forEach((k, list) -> {
            Map<String, BigDecimal> cols = new LinkedHashMap<>();
            columns.forEach(c -> cols.put(c.code(), BigDecimal.ZERO));
            Amounts sum = Amounts.ZERO;
            for (RegisterRow r : list) {
                r.components().forEach((code, v) -> cols.merge(code, v, BigDecimal::add));
                sum = sum.plus(r.amounts());
            }
            out.add(new SummaryRow(dimension, k.orElse(null), null, null, list.size(), cols, sum));
        });
        out.sort(Comparator.comparing((SummaryRow s) -> s.id() == null));
        return out;
    }

    private static SummaryRow label(SummaryRow s, Map<UUID, Label> labels) {
        Label l = s.id() == null ? null : labels.get(s.id());
        return withLabel(s, l == null ? null : l.code(), l == null ? null : l.name());
    }

    private static SummaryRow withLabel(SummaryRow s, String code, String name) {
        return new SummaryRow(s.dimension(), s.id(), code, name, s.headcount(), s.components(), s.amounts());
    }

    private String legalEntityName(UUID legalEntityId, LocalDate month) {
        LegalEntityProfiles p = profiles.getIfAvailable();
        if (p == null) {
            return null;
        }
        try {
            return p.asOf(legalEntityId, periodEnd(month)).map(LegalEntityProfiles.Profile::legalNameVi).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static LocalDate periodEnd(LocalDate month) {
        return month.withDayOfMonth(1).plusMonths(1).minusDays(1);
    }
}
