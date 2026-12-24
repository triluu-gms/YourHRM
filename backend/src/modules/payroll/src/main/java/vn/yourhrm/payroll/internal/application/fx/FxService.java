package vn.yourhrm.payroll.internal.application.fx;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.ExchangeRates;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.fx.FxRules;
import vn.yourhrm.payroll.internal.domain.fx.FxRules.Applied;
import vn.yourhrm.payroll.internal.domain.fx.FxRules.Policy;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.fx.FxStore;
import vn.yourhrm.payroll.internal.infra.fx.FxStore.ConversionRow;
import vn.yourhrm.payroll.internal.infra.fx.FxStore.PolicyRow;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.SalaryVersion;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Multi-currency salaries (BR-PAY-013, Phase 2; IF-PAY-C-33).
 *
 * <ul>
 * <li><b>Policy</b> per legal entity or tenant-wide, effective-dated: the Core rate type and the date rule
 * (PAY_DATE / PERIOD_END / PERIOD_START). Without one, {@link FxRules#DEFAULT} (BANK_BUY on the pay date): the
 * calculation is not blocked, the conversion is marked {@code defaultPolicy} and the run shows the WARN exception
 * {@code FX_DEFAULT_POLICY} for the employee (decision PAY-P2-02).
 * <li><b>Conversion</b>: before the kernel, each salary version in a foreign currency is converted to whole VND with
 * the rate in effect on the rule's date ({@link ExchangeRates#rateAsOf}: the latest rate on or before it). The base,
 * agreed net, declared SI salary and contract allowances are converted; SI and PIT are then computed on VND only. No
 * rate is a 422 {@code fx-rate-missing} (the employee's snapshot records the error; nothing is guessed).
 * <li>The rates used are returned with the assembled input and kept per run in {@code pay.fx_conversion}.
 * </ul>
 */
@Service
public class FxService {

    public record PolicyInput(UUID legalEntityId, String rateType, String rateDateRule, LocalDate validFrom,
            LocalDate validTo) {
    }

    public record PolicyView(UUID id, UUID legalEntityId, String rateType, String rateDateRule, LocalDate validFrom,
            LocalDate validTo, int version) {
    }

    public record ConversionView(UUID employmentId, int calcSeq, Applied applied) {
    }

    /** VND salary versions and the rates used (empty when every version is in VND). */
    public record Converted(List<SalaryVersion> versions, List<Applied> applied) {
    }

    private final FxStore store;
    private final ObjectProvider<ExchangeRates> rates;

    public FxService(FxStore store, ObjectProvider<ExchangeRates> rates) {
        this.store = store;
        this.rates = rates;
    }

    // ============================================================================================ policies

    @PayTransactional(readOnly = true)
    public List<PolicyView> policies() {
        return store.policies().stream().map(FxService::view).toList();
    }

    @PayTransactional
    public PolicyView create(PolicyInput in) {
        EffectivePeriod p = new EffectivePeriod(in.validFrom(), in.validTo());
        UUID id = store.insertPolicy(in.legalEntityId(), FxRules.rateType(in.rateType()),
                FxRules.dateRule(in.rateDateRule()), p.validFrom(), p.validTo());
        return view(store.policy(id).orElseThrow());
    }

    @PayTransactional
    public PolicyView update(UUID id, PolicyInput in, int version) {
        store.policy(id).orElseThrow(() -> ApiException.notFound("Exchange rate policy", id));
        EffectivePeriod p = new EffectivePeriod(in.validFrom(), in.validTo());
        if (!store.updatePolicy(id, FxRules.rateType(in.rateType()), FxRules.dateRule(in.rateDateRule()),
                p.validFrom(), p.validTo(), version)) {
            throw ApiException.conflict("stale-version", "The exchange rate policy was changed by someone else");
        }
        return view(store.policy(id).orElseThrow());
    }

    @PayTransactional
    public void delete(UUID id, int version) {
        store.policy(id).orElseThrow(() -> ApiException.notFound("Exchange rate policy", id));
        if (!store.deletePolicy(id, version)) {
            throw ApiException.conflict("stale-version", "The exchange rate policy was changed by someone else");
        }
    }

    @PayTransactional(readOnly = true)
    public List<ConversionView> conversions(UUID runId) {
        return store.conversions(runId).stream()
                .map((ConversionRow r) -> new ConversionView(r.employmentId(), r.calcSeq(), r.applied())).toList();
    }

    // ============================================================================================ conversion

    /** The policy of the legal entity on {@code asOf}. */
    public Policy policy(UUID legalEntityId, LocalDate asOf) {
        return store.policyInForce(legalEntityId, asOf).map(p -> new Policy(p.rateType(), p.rateDateRule(), false))
                .orElse(FxRules.DEFAULT);
    }

    /**
     * The versions in VND for a pay period ({@code periodStart}..{@code periodEnd}, paid on {@code payDate}); runs in
     * the caller's transaction. VND versions are returned as they are and never touch Core.
     */
    public Converted toVnd(UUID legalEntityId, LocalDate periodStart, LocalDate periodEnd, LocalDate payDate,
            List<SalaryVersion> versions) {
        if (versions.stream().noneMatch(v -> FxRules.foreign(v.currencyCode()))) {
            return new Converted(versions, List.of());
        }
        Policy policy = policy(legalEntityId, periodEnd);
        LocalDate asked = FxRules.askedDate(policy.rateDateRule(), periodStart, periodEnd, payDate);
        ExchangeRates api = rates.getIfAvailable();
        List<SalaryVersion> out = new ArrayList<>();
        List<Applied> applied = new ArrayList<>();
        for (SalaryVersion v : versions) {
            if (!FxRules.foreign(v.currencyCode())) {
                out.add(v);
                continue;
            }
            String ccy = v.currencyCode().strip().toUpperCase(Locale.ROOT);
            ExchangeRates.Rate r = api == null ? null
                    : api.rateAsOf(ccy, FxRules.VND, policy.rateType(), asked).orElse(null);
            if (r == null || r.rate() == null || r.rate().signum() <= 0) {
                throw ApiException.unprocessable("fx-rate-missing", "No " + policy.rateType() + " rate " + ccy
                        + "/VND on or before " + asked + " in Core's exchange rates (BR-PAY-013)",
                        Map.of("currency", ccy, "rateType", policy.rateType(), "date", asked.toString()));
            }
            BigDecimal rate = r.rate();
            List<Map<String, Object>> allowances = new ArrayList<>();
            for (Map<String, Object> a : v.allowances()) {
                Map<String, Object> m = new LinkedHashMap<>(a);
                Object amount = a.get("amount");
                if (amount != null) {
                    m.put("amount", FxRules.toVnd(new BigDecimal(amount.toString()), rate));
                }
                allowances.add(m);
            }
            out.add(new SalaryVersion(v.salaryRecordId(), v.employmentId(), v.payBasis(), v.salaryKind(),
                    FxRules.toVnd(v.baseSalaryAmount(), rate), FxRules.toVnd(v.agreedNetAmount(), rate),
                    FxRules.toVnd(v.siSalaryAmount(), rate), FxRules.VND, v.payScaleCode(), v.payScaleStepCode(),
                    v.probationPct(), allowances, v.validFrom(), v.validTo()));
            applied.add(new Applied(v.salaryRecordId(), ccy, FxRules.VND, policy.rateType(), policy.rateDateRule(),
                    asked, r.rateDate(), rate, r.source(), r.tenantOverride(), policy.byDefault()));
        }
        return new Converted(out, applied);
    }

    /** Keeps the rates a run used for one employment (written with the input snapshot, replaced per calc_seq). */
    public void record(UUID runId, UUID employmentId, int calcSeq, List<Applied> applied) {
        store.replaceConversions(runId, employmentId, calcSeq, applied);
    }

    private static PolicyView view(PolicyRow p) {
        return new PolicyView(p.id(), p.legalEntityId(), p.rateType(), p.rateDateRule(), p.validFrom(), p.validTo(),
                p.version());
    }
}
