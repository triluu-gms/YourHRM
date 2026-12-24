package vn.yourhrm.payroll.internal.application.run;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.api.PayrollRunStatusChanged;
import vn.yourhrm.payroll.internal.application.formula.CompiledFormulaCache;
import vn.yourhrm.payroll.internal.application.formula.PayrollCatalogService;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernel;
import vn.yourhrm.payroll.internal.domain.run.RunResults;
import vn.yourhrm.payroll.internal.domain.run.RunSnapshot;
import vn.yourhrm.payroll.internal.infra.PayOutbox;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.AttVersion;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.expression.YflType;

/**
 * What the run services share: the status event of a run, and the evaluation of a sealed input snapshot (the second
 * pass of the calculation and the replay of US-PAY-041 run the same code).
 */
@Component
class RunSupport {

    /** The evaluation of one snapshot: a result, or the error that stopped it. */
    record Evaluation(CalcResult result, String errorCode, String errorMessage, Map<String, Object> header) {

        boolean failed() {
            return result == null;
        }
    }

    private final PayOutbox outbox;
    private final JsonMapper json;
    private final CompiledFormulaCache compiled;
    private final PayrollCatalogService catalogs;
    private final vn.yourhrm.payroll.internal.application.settlement.FinalSettlementService settlements;
    // Dev2 pay-p2: a simulation publishes no status event (BR-PAY-073)
    private final vn.yourhrm.payroll.internal.application.runscope.RunScopePolicy scopes;

    RunSupport(PayOutbox outbox, JsonMapper json, CompiledFormulaCache compiled, PayrollCatalogService catalogs,
            vn.yourhrm.payroll.internal.application.settlement.FinalSettlementService settlements,
            vn.yourhrm.payroll.internal.application.runscope.RunScopePolicy scopes) {
        this.scopes = scopes;
        this.settlements = settlements;
        this.outbox = outbox;
        this.json = json;
        this.compiled = compiled;
        this.catalogs = catalogs;
    }

    /** Publishes {@code pay.PayrollRunStatusChanged}; returns the event id. Inside the Payroll transaction. */
    UUID published(RunRow run, String status, String previous, List<AttVersion> held) {
        if (scopes.simulation(run.id())) {
            return null;
        }
        List<PayrollRunStatusChanged.HeldVersion> versions = new ArrayList<>();
        if (held != null) {
            held.forEach(v -> versions.add(new PayrollRunStatusChanged.HeldVersion(v.attPeriodId(),
                    v.resultVersion(), v.employmentId())));
        }
        if (run.finalSettlementId() != null) {
            // US-PAY-087: the final settlement follows its run
            settlements.runStatusChanged(run.finalSettlementId(), run.id(), status);
        }
        return outbox.publish(new PayrollRunStatusChanged(TenantContext.current().tenantId(), run.legalEntityId(),
                run.id(), run.runNo(), run.payGroupId(), run.payPeriodId(), run.periodMonth(), run.runType(), status,
                previous, versions));
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> payload(String text) {
        return json.readValue(text, Map.class);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> header(Map<String, Object> payload) {
        Object h = payload.get("header");
        return h instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    /** Decodes and calculates a sealed snapshot, with the PIT finalisation adjustment it recorded (US-PAY-080). */
    Evaluation evaluate(Map<String, Object> payload, LocalDate periodStart) {
        Map<String, Object> header = header(payload);
        if (header.get("error") != null) {
            return new Evaluation(null, String.valueOf(header.get("error")), String.valueOf(header.get("message")),
                    header);
        }
        UUID tenant = TenantContext.current().tenantId();
        try {
            CalcInput in = RunSnapshot.decode(payload, ref -> compiled.get(tenant, ref.versionId(), ref.expression(),
                    ref.languageVersion(), YflType.DECIMAL, () -> catalogs.asOf(periodStart)));
            CalcResult r = PayrollKernel.calculate(in);
            if (header.get("pitFinalisation") instanceof Map<?, ?> f) {
                r = RunResults.withPitFinalisation(r, decimal(f.get("payable")), decimal(f.get("refund")));
            }
            return new Evaluation(r, null, null, header);
        } catch (CalcError e) {
            return new Evaluation(null, e.code(), e.getMessage(), header);
        } catch (IllegalStateException e) {
            return new Evaluation(null, "formula-not-compilable", e.getMessage(), header);
        }
    }

    /** The kernel input a sealed snapshot recorded (the retro recalculation reuses its attendance and inputs). */
    CalcInput decode(Map<String, Object> payload, LocalDate periodStart) {
        UUID tenant = TenantContext.current().tenantId();
        return RunSnapshot.decode(payload, ref -> compiled.get(tenant, ref.versionId(), ref.expression(),
                ref.languageVersion(), YflType.DECIMAL, () -> catalogs.asOf(periodStart)));
    }

    @SuppressWarnings("unchecked")
    static List<String> strings(Object v) {
        if (v instanceof List<?> l) {
            List<String> out = new ArrayList<>();
            l.forEach(x -> {
                if (x != null) {
                    out.add(x.toString());
                }
            });
            return out;
        }
        return List.of();
    }

    static List<UUID> uuids(Object v) {
        return strings(v).stream().map(UUID::fromString).toList();
    }

    static BigDecimal decimal(Object v) {
        if (v == null) {
            return BigDecimal.ZERO;
        }
        return v instanceof BigDecimal b ? b : new BigDecimal(v.toString());
    }

    String json(Object value) {
        return json.writeValueAsString(value);
    }

    <T> T read(String text, Class<T> type) {
        return json.readValue(text, type);
    }
}
