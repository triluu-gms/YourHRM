package vn.yourhrm.payroll.internal.application.run;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.AttendanceResults;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.Assembled;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.Overrides;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.PitOptions;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.RunScope;
import vn.yourhrm.payroll.internal.application.pitretro.PitRetroService;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Adjustment;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.AttendanceLine;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.pitretro.PitRetro;
import vn.yourhrm.payroll.internal.domain.run.RetroDeltas;
import vn.yourhrm.payroll.internal.domain.run.RunTypes;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.PeriodRow;
import vn.yourhrm.payroll.internal.infra.retro.RetroStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;

/**
 * Retro pay (US-PAY-086, decision P14-03): the open retro cases of an employment (US-PAY-085) are paid by the next
 * REGULAR or FINAL_SETTLEMENT run. Each origin period is recalculated "as known now" — today's People data, the origin
 * period's own legal values, the attendance and variable inputs the origin run used plus T&amp;A's retro delta lines
 * of that period — and compared per component with what the origin run and earlier retro payments already paid. The
 * differences become kernel {@link Adjustment adjustments} of the paying run ({@code RETRO:yyyy-MM} lines, taxed in
 * the payment month) and {@code pay.retro_item} rows; the recalculated SI contributions are posted for the origin
 * month when the paying run is approved.
 */
@Component
class RetroPay {

    /** What the snapshot of one employment carries. */
    record Outcome(List<Adjustment> adjustments, List<Map<String, Object>> header) {
        static final Outcome NONE = new Outcome(List.of(), List.of());
    }

    /** Retro case header key: the origin month whose legal values were missing under ORIGIN_MONTH (PAY-P2-19). */
    static final String PIT_RETRO_PARAMS_MISSING = "pitRetroParamsMissing";

    private final RunStore runs;
    private final RetroStore retro;
    private final PayGroupStore groups;
    private final CalcInputAssembler assembler;
    private final RunSupport support;
    private final ObjectProvider<AttendanceResults> attendance;
    private final PitRetroService pitRetro;

    RetroPay(RunStore runs, RetroStore retro, PayGroupStore groups, CalcInputAssembler assembler, RunSupport support,
            ObjectProvider<AttendanceResults> attendance, PitRetroService pitRetro) {
        this.runs = runs;
        this.retro = retro;
        this.groups = groups;
        this.assembler = assembler;
        this.support = support;
        this.attendance = attendance;
        this.pitRetro = pitRetro;
    }

    static boolean pays(String runType) {
        return RunTypes.REGULAR.equals(runType) || RunTypes.FINAL_SETTLEMENT.equals(runType);
    }

    /** Prepare: the run takes the open cases of its employments (earlier origin periods of its legal entity). */
    void claim(RunRow run, PeriodRow period, Collection<UUID> employments) {
        retro.release(run.id());
        pitRetro.reset(run.id()); // BR-PAY-064: rewritten by the snapshot
        if (pays(run.runType())) {
            retro.include(run.id(), run.legalEntityId(), period.periodMonth(), employments);
        }
    }

    /** Snapshot: the deltas of the employment's cases included in the run (none when the run pays no retro). */
    Outcome deltas(RunRow run, UUID employmentId, UUID personId, ProfileRow profile, UUID targetAttResultId,
            Map<String, UUID> componentIds) {
        if (!pays(run.runType())) {
            return Outcome.NONE;
        }
        List<RetroStore.Case> cases = retro.list(null, employmentId, "INCLUDED", run.id());
        if (cases.isEmpty()) {
            return Outcome.NONE;
        }
        List<AttendanceResults.Line> retroLines = retroLines(targetAttResultId, employmentId);
        List<Adjustment> adjustments = new ArrayList<>();
        List<Map<String, Object>> header = new ArrayList<>();
        for (RetroStore.Case c : cases) {
            RunRow origin = runs.run(c.originRunId(), false).orElseThrow();
            PeriodRow period = groups.period(origin.payGroupId(), c.originPayPeriodId()).orElseThrow();
            RunStore.Snapshot snap = runs.snapshots(origin.id(), origin.periodMonth(), origin.calcSeq(),
                    List.of(employmentId)).get(employmentId);
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("caseId", c.id());
            h.put("originRunId", origin.id());
            h.put("originMonth", c.originPeriodMonth());
            if (snap == null) {
                h.put("error", "origin-snapshot-missing");
                header.add(h);
                continue;
            }
            CalcInput originInput = support.decode(support.payload(snap.payload()), period.periodStart());
            List<AttendanceLine> att = RetroDeltas.withRetroLines(originInput.attendance(),
                    lines(retroLines, period.periodStart(), period.periodEnd()), period.periodEnd());
            RetroDeltas.Recalculation rc;
            try {
                Assembled a = assembler.assemble(profile, period, new Overrides(null, att, originInput.inputs(),
                        false), new PitOptions(origin.pitMonthMode(), origin.id()), new RunScope(RunTypes.REGULAR,
                                false, null));
                CalcInput in = a.input().withAttendanceAndInputs(att, originInput.inputs());
                rc = RetroDeltas.recalculate(in, retro.originAmounts(origin.id(), origin.periodMonth(),
                        employmentId), retro.paidAmounts(origin.id(), employmentId));
            } catch (CalcError e) {
                h.put("error", e.code());
                header.add(h);
                continue;
            }
            CalcResult recalculated = rc.result();
            List<RetroDeltas.Delta> deltas = rc.deltas();
            List<Adjustment> caseAdjustments = RetroDeltas.adjustments(deltas, c.originPeriodMonth(),
                    period.periodStart(), period.periodEnd());
            // BR-PAY-064 (Dev3 pay-p2): unchanged under PAYMENT_MONTH (default); under ORIGIN_MONTH the PIT of the
            // origin month is recalculated and the difference carried as a PIT_RETRO deduction
            PitRetroService.Applied taxed = pitRetro.apply(run.id(), taxMonth(run), c.id(), employmentId, personId,
                    c.legalEntityId(), taxMonth(origin), period.periodStart(), period.periodEnd(), caseAdjustments);
            if (taxed.recalculated()) {
                runs.componentIds(PitRetro.COMPONENTS);
                h.put("pitRetro", PitRetroService.ORIGIN_MONTH);
            } else if (taxed.originParamsMissing() != null) {
                // PAY-P2-19: taxed in the payment month for lack of the origin month's legal values (WARN finding)
                h.put(PIT_RETRO_PARAMS_MISSING, taxed.originParamsMissing().toString());
            }
            adjustments.addAll(taxed.adjustments());
            List<Map<String, Object>> items = new ArrayList<>();
            boolean contribution = false;
            for (RetroDeltas.Delta d : deltas) {
                UUID componentId = componentIds.get(d.code());
                if (componentId == null) {
                    componentId = runs.componentIds(Map.of()).get(d.code());
                }
                retro.insertItem(new RetroStore.NewItem(c.id(), employmentId, c.legalEntityId(),
                        c.originPeriodMonth(), origin.id(), componentId, d.code(), d.original(), d.recalculated(),
                        d.delta(), d.taxableDelta(), c.causes().getFirst(), run.id()));
                contribution |= d.kind().endsWith("_CONTRIBUTION");
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("code", d.code());
                item.put("delta", d.delta());
                items.add(item);
            }
            h.put("items", items);
            if (contribution) {
                // the origin month's SI history is restated when the paying run is approved
                List<Map<String, Object>> cs = new ArrayList<>();
                for (CalcResult.Contribution x : recalculated.contributions()) {
                    Map<String, Object> cm = new LinkedHashMap<>();
                    cm.put("type", x.type());
                    cm.put("status", x.status());
                    cm.put("reason", x.reason());
                    cm.put("basis", x.basis());
                    cm.put("cap", x.cap());
                    cm.put("eeRatePct", x.eeRatePct());
                    cm.put("erRatePct", x.erRatePct());
                    cm.put("employee", x.employee());
                    cm.put("employer", x.employer());
                    cs.add(cm);
                }
                h.put("contributions", cs);
            }
            header.add(h);
        }
        return new Outcome(adjustments, header);
    }

    /** The PIT month of a run (BR-PAY-064 recalculates the origin run's PIT month). */
    private static LocalDate taxMonth(RunRow r) {
        return (r.taxMonth() != null ? r.taxMonth() : r.periodMonth()).withDayOfMonth(1);
    }

    private List<AttendanceResults.Line> retroLines(UUID resultId, UUID employmentId) {
        AttendanceResults api = attendance.getIfAvailable();
        if (resultId == null || api == null) {
            return List.of();
        }
        return api.lines(resultId).stream().filter(l -> l.retro() && employmentId.equals(l.employmentId())).toList();
    }

    /** The T&amp;A retro delta lines of the origin period (their original segment lies in it). */
    private static List<RetroDeltas.RetroLine> lines(List<AttendanceResults.Line> all, LocalDate start,
            LocalDate end) {
        List<RetroDeltas.RetroLine> out = new ArrayList<>();
        for (AttendanceResults.Line l : all) {
            LocalDate from = l.originalSegmentFrom() != null ? l.originalSegmentFrom() : l.segmentFrom();
            if (from != null && !from.isBefore(start) && !from.isAfter(end)) {
                out.add(new RetroDeltas.RetroLine(from, l.category(), l.quantity(), l.precededByDayOt()));
            }
        }
        return out;
    }

    /** The case ids a snapshot header paid (approval). */
    static Set<UUID> caseIds(Object header) {
        Set<UUID> out = new LinkedHashSet<>();
        if (header instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && m.get("caseId") != null) {
                    out.add(UUID.fromString(m.get("caseId").toString()));
                }
            }
        }
        return out;
    }

    /**
     * PAY-P2-19: the origin months of a snapshot header's retro cases taxed in the payment month because ORIGIN_MONTH
     * lacked their legal values (sorted, distinct).
     */
    static List<String> pitRetroParamsMissing(Object header) {
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        if (header instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && m.get(PIT_RETRO_PARAMS_MISSING) != null) {
                    out.add(m.get(PIT_RETRO_PARAMS_MISSING).toString());
                }
            }
        }
        return List.copyOf(out);
    }

    static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
