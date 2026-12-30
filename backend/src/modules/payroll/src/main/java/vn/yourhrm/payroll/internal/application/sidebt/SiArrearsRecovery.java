package vn.yourhrm.payroll.internal.application.sidebt;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Deduction;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Recovery;
import vn.yourhrm.payroll.internal.domain.component.LockedFlags;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.payroll.internal.infra.sidebt.SiDebtStore;
import vn.yourhrm.payroll.internal.infra.sidebt.SiDebtStore.EmployeeDebt;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Automatic recovery of employee SI arrears by later runs (BR-PAY-049, decision PAY-P2C-01, {@code [verify-legal]}).
 * <ul>
 * <li><b>Input</b> ({@link #deductions}): each OPEN {@code pay.si_debt_employee} of the employment whose origin month
 * is before the run's period is a STATUTORY deduction of the system component
 * {@value LockedFlags#SI_ARREARS_RECOVERY}, of the whole remaining amount, after SI and PIT and before every other
 * deduction (the oldest arrear first; priorities below any order's). The deduction step never takes the net below
 * zero: what is not covered stays OPEN for the next run (no % cap of its own). A final settlement recovers the rest
 * within the net the same way; what is still owed stays OPEN to be recovered by hand.</li>
 * <li><b>Switch</b>: setting {@value #AUTO_RECOVER} per legal entity, default true; off = recovered by hand or waived
 * as before.</li>
 * <li><b>Recording</b> ({@link #recordApproved}, through {@code RecoveryLedger} when the run is APPROVED): a RUN
 * recovery row with the run id per arrear (never more than what is left of it); <b>reversal</b> ({@link #reverseRun}, when the
 * run is unlocked or reversed): a REVERSAL row per recovery of the run, the amount opened again.</li>
 * </ul>
 * Runs in the caller's Payroll transaction.
 */
@Component
public class SiArrearsRecovery implements SettingCatalogue {

    /** Source of the kernel deduction (CalcResult.Recovery.source). */
    public static final String SOURCE = "SI_ARREARS";
    /** Setting per legal entity: recover employee SI arrears automatically in later runs (default true). */
    static final String AUTO_RECOVER = "pay.si_arrears.auto_recover";
    /** Below every deduction order's priority, so arrears go first among the STATUTORY deductions. */
    static final int BASE_PRIORITY = -1_000_000;

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    private final SiDebtStore store;
    private final ComponentStore components;
    private final ObjectProvider<Settings> settings;
    private final BusinessClock clock;

    SiArrearsRecovery(SiDebtStore store, ComponentStore components, ObjectProvider<Settings> settings,
            BusinessClock clock) {
        this.store = store;
        this.clock = clock;
        this.components = components;
        this.settings = settings;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(new SettingDefinition(AUTO_RECOVER, "BOOL", List.of(), true, Set.of("TENANT", "LEGAL_ENTITY"),
                true, false,
                "Tự thu hồi khoản BHXH người lao động còn nợ ở các kỳ lương sau (sau BHXH và thuế TNCN, không làm âm"
                        + " lương thực lĩnh)",
                "Recover the employee SI arrears automatically in later runs (after SI and PIT, never below a zero"
                        + " net pay)"));
    }

    /**
     * The STATUTORY deductions of the open arrears of an employment in a period, oldest first; none when the legal
     * entity switched the automatic recovery off, or when a tenant component {@value LockedFlags#SI_ARREARS_RECOVERY}
     * that is not the system one is in the way.
     */
    public List<Deduction> deductions(UUID employmentId, LocalDate periodMonth, LocalDate asOf) {
        LocalDate month = periodMonth.withDayOfMonth(1);
        List<EmployeeDebt> open = store.debts(null, employmentId, "OPEN").stream()
                .filter(d -> d.originMonth().isBefore(month)).toList();
        if (open.isEmpty() || !enabled(open.getFirst().legalEntityId(), asOf)) {
            return List.of();
        }
        if (components.componentByCode(LockedFlags.SI_ARREARS_RECOVERY).map(c -> !c.system()).orElse(false)) {
            return List.of();
        }
        List<Deduction> out = new ArrayList<>();
        int i = 0;
        for (EmployeeDebt d : open) {
            BigDecimal remaining = d.owed().subtract(d.recovered());
            if (remaining.signum() <= 0) {
                continue;
            }
            out.add(new Deduction(d.id().toString(), SOURCE, "STATUTORY", LockedFlags.SI_ARREARS_RECOVERY,
                    "Thu hồi BHXH truy thu tháng " + MONTH.format(d.originMonth()), BASE_PRIORITY + i++, remaining,
                    null, null, null, remaining, true));
        }
        return out;
    }

    /** Records what an approved run recovered of an arrear; idempotent per run (a recording not taken back). */
    public void recordApproved(UUID runId, UUID employmentId, UUID debtId, LocalDate date, Recovery r) {
        if (r.recovered() == null || r.recovered().signum() <= 0) {
            return;
        }
        EmployeeDebt d = store.debt(debtId, true).orElse(null);
        if (d == null || !d.employmentId().equals(employmentId) || !"OPEN".equals(d.status())) {
            return; // waived or recovered by hand since the calculation: nothing more to take
        }
        if (!active(store.recoveriesOfRun(runId)).stream().filter(x -> x.debtId().equals(debtId)).toList()
                .isEmpty()) {
            return;
        }
        BigDecimal amount = r.recovered().min(d.owed().subtract(d.recovered()));
        if (amount.signum() > 0) {
            store.recover(debtId, amount, date, runId, "Payroll run", "RUN");
        }
    }

    /** Takes back every recovery of the run still standing (run unlocked or reversed); a no-op otherwise. */
    public void reverseRun(UUID runId) {
        LocalDate date = clock.today();
        for (SiDebtStore.Recovery x : active(store.recoveriesOfRun(runId))) {
            store.debt(x.debtId(), true);
            store.reverseRecovery(x, date, "Payroll run unlocked / reversed");
        }
    }

    /** The RUN recoveries not taken back by a REVERSAL (a MANUAL one naming the run is the C&amp;B's, left alone). */
    private static List<SiDebtStore.Recovery> active(List<SiDebtStore.Recovery> rows) {
        Set<UUID> reversed = new HashSet<>();
        rows.stream().filter(x -> "REVERSAL".equals(x.kind())).forEach(x -> reversed.add(x.reversesId()));
        return rows.stream().filter(x -> "RUN".equals(x.kind()) && !reversed.contains(x.id())).toList();
    }

    private boolean enabled(UUID legalEntityId, LocalDate asOf) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return true;
        }
        try {
            return s.booleanValue(AUTO_RECOVER, new Settings.Scope(legalEntityId, null), asOf);
        } catch (RuntimeException e) {
            return true;
        }
    }
}
