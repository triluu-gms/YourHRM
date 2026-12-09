package vn.yourhrm.saas.internal.application.golive;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore.ComparisonNote;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore.Plan;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.onboarding.PayrollComparisonSource;
import vn.yourhrm.shared.common.onboarding.PayrollComparisonSource.Amount;
import vn.yourhrm.shared.common.onboarding.PayrollComparisonSource.ComparisonRun;

/**
 * The one-month payroll comparison (BR-SAAS-073, US-SAAS-069/070): the customer's legacy final payroll
 * ({@code PAY_LEGACY_PAYROLL}, Payroll's import type, items mapped to Payroll elements) against a COMPARISON run of the
 * same legal entity and month (calculated from the imported inputs, never approvable, cancelled afterwards in
 * Payroll's run lifecycle). Per employee and element: legacy, YourHRM, difference, within the plan's tolerance or not,
 * and a note per difference; exported as CSV (UTF-8 with BOM, opens in Excel).
 *
 * <p>{@code [high-uncertainty]}: matching is by employee number and mapped element code; legacy items without a mapping
 * are listed as UNMAPPED and an element present on one side only is a difference against zero. The default tolerance
 * is 0 VND per employee × element (cut-over plan {@code comparison_tolerance}).
 */
@Service
public class ComparisonService {

    /** {@code status} MATCHED, DIFFERENT, UNMAPPED (legacy item without a Payroll element). */
    public record Row(String employeeNo, String fullName, String elementCode, String legacyCodes,
            BigDecimal legacyAmount, BigDecimal yourhrmAmount, BigDecimal difference, String status, String note) {
    }

    public record ComparisonView(UUID planId, UUID runId, String runNo, String runStatus, String periodMonth,
            BigDecimal tolerance, int employeeCount, int differenceCount, int unmappedCount, int notedCount,
            List<Row> rows) {
    }

    public record NoteRequest(String employeeNo, String elementCode, String note) {
    }

    private final GoLiveStore store;
    private final GoLiveService plans;
    private final ObjectProvider<PayrollComparisonSource> source;

    ComparisonService(GoLiveStore store, GoLiveService plans, ObjectProvider<PayrollComparisonSource> source) {
        this.store = store;
        this.plans = plans;
        this.source = source;
    }

    @SaasTransactional(readOnly = true)
    public ComparisonView compare(UUID planId, UUID runId) {
        Plan p = plans.visible(planId, SaasPermissions.GOLIVE_VIEW, false);
        return build(p, runId);
    }

    @SaasTransactional
    public ComparisonView note(UUID planId, UUID runId, NoteRequest r) {
        Plan p = plans.visible(planId, SaasPermissions.GOLIVE_UPDATE, false);
        run(p, runId);
        if (r == null || r.employeeNo() == null || r.elementCode() == null || r.note() == null
                || r.note().isBlank()) {
            throw ApiException.unprocessable("note-required", "The employee, the element and a note are required");
        }
        store.upsertComparisonNote(p.id(), p.legalEntityId(), runId, r.employeeNo().strip(), r.elementCode().strip(),
                r.note().strip());
        return build(p, runId);
    }

    @SaasTransactional(readOnly = true)
    public byte[] csv(UUID planId, UUID runId) {
        ComparisonView v = compare(planId, runId);
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("employee_no,full_name,element_code,legacy_codes,legacy_amount,yourhrm_amount,difference,status,note\n");
        for (Row r : v.rows()) {
            sb.append(String.join(",", cell(r.employeeNo()), cell(r.fullName()), cell(r.elementCode()),
                    cell(r.legacyCodes()), num(r.legacyAmount()), num(r.yourhrmAmount()), num(r.difference()),
                    cell(r.status()), cell(r.note()))).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private ComparisonView build(Plan p, UUID runId) {
        ComparisonRun run = run(p, runId);
        PayrollComparisonSource src = source();
        Map<String, String> names = new HashMap<>();
        Map<String, BigDecimal> legacy = new TreeMap<>();
        Map<String, List<String>> legacyCodes = new HashMap<>();
        List<Row> unmapped = new ArrayList<>();
        for (Amount a : src.legacy(p.legalEntityId(), run.periodMonth())) {
            names.putIfAbsent(a.employeeNo(), a.fullName());
            if (a.elementCode() == null) {
                unmapped.add(new Row(a.employeeNo(), a.fullName(), null, a.sourceCode(), a.amount(), null, null,
                        "UNMAPPED", null));
                continue;
            }
            String k = a.employeeNo() + "|" + a.elementCode();
            legacy.merge(k, a.amount(), BigDecimal::add);
            legacyCodes.computeIfAbsent(k, x -> new ArrayList<>()).add(a.sourceCode());
        }
        Map<String, BigDecimal> ours = new HashMap<>();
        java.util.Set<String> compared = new java.util.HashSet<>();
        legacy.keySet().forEach(k -> compared.add(k.substring(k.indexOf('|') + 1)));
        java.util.Set<String> employees = new java.util.TreeSet<>();
        legacy.keySet().forEach(k -> employees.add(k.substring(0, k.indexOf('|'))));
        for (Amount a : src.results(runId)) {
            names.putIfAbsent(a.employeeNo(), a.fullName());
            if (compared.contains(a.elementCode())) {
                ours.merge(a.employeeNo() + "|" + a.elementCode(), a.amount(), BigDecimal::add);
                employees.add(a.employeeNo());
            }
        }
        Map<String, String> notes = new HashMap<>();
        for (ComparisonNote n : store.comparisonNotes(runId)) {
            notes.put(n.employeeNo() + "|" + n.elementCode(), n.note());
        }
        BigDecimal tol = p.comparisonTolerance();
        List<Row> rows = new ArrayList<>();
        for (String e : employees) {
            for (String el : new java.util.TreeSet<>(compared)) {
                String k = e + "|" + el;
                BigDecimal l = legacy.get(k);
                BigDecimal o = ours.get(k);
                if (l == null && o == null) {
                    continue;
                }
                BigDecimal diff = (o == null ? BigDecimal.ZERO : o).subtract(l == null ? BigDecimal.ZERO : l);
                String status = diff.abs().compareTo(tol) <= 0 ? "MATCHED" : "DIFFERENT";
                rows.add(new Row(e, names.get(e), el, legacyCodes.containsKey(k) ? String.join("+", legacyCodes.get(k))
                        : null, l, o, diff, status, notes.get(k)));
            }
        }
        rows.addAll(unmapped);
        int differences = (int) rows.stream().filter(r -> "DIFFERENT".equals(r.status())).count();
        int noted = (int) rows.stream().filter(r -> !"MATCHED".equals(r.status()) && r.note() != null).count();
        return new ComparisonView(p.id(), run.runId(), run.runNo(), run.status(),
                run.periodMonth().toString().substring(0, 7), tol, employees.size(), differences, unmapped.size(),
                noted, rows);
    }

    private ComparisonRun run(Plan p, UUID runId) {
        ComparisonRun run = source().run(runId).filter(r -> r.legalEntityId().equals(p.legalEntityId()))
                .orElseThrow(() -> ApiException.notFound("Payroll run", runId));
        if (!"COMPARISON".equals(run.runType())) {
            throw ApiException.unprocessable("not-a-comparison-run", "Run " + run.runNo() + " is a "
                    + run.runType() + " run; the go-live comparison uses a COMPARISON run");
        }
        return run;
    }

    private PayrollComparisonSource source() {
        PayrollComparisonSource s = source.getIfAvailable();
        if (s == null) {
            throw ApiException.conflict("payroll-unavailable", "Payroll is not available");
        }
        return s;
    }

    private static String cell(String s) {
        if (s == null) {
            return "";
        }
        String v = s;
        if (!v.isEmpty() && "=+-@".indexOf(v.charAt(0)) >= 0) {
            v = "'" + v; // no formula injection in Excel
        }
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    private static String num(BigDecimal b) {
        return b == null ? "" : b.toPlainString();
    }
}
