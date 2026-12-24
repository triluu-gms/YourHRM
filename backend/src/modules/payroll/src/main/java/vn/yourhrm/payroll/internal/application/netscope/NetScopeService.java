package vn.yourhrm.payroll.internal.application.netscope;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.NetScope;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.netscope.NetScopeStore;
import vn.yourhrm.payroll.internal.infra.netscope.NetScopeStore.RuleRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The configurable net scope of NET employees (BR-PAY-021, Phase 2).
 *
 * <ul>
 * <li>A <b>rule</b> lists the component codes the agreed net guarantees besides the base salary, for one pay group or
 * tenant-wide, effective-dated (no overlap per pay group / tenant).
 * <li><b>Resolution</b> for an employment on a date: People's per-employee scope of the salary version in force
 * ({@code net_guaranteed_scope}), else the pay group's rule, else the tenant-wide rule, else none = the fixed Phase 1
 * scope (R2-19). Off by default: the golden packs do not change.
 * </ul>
 */
@Service
public class NetScopeService {

    public static final String SALARY_RECORD = "SALARY_RECORD";
    public static final String PAY_GROUP = "PAY_GROUP";
    public static final String TENANT = "TENANT";

    public record RuleInput(UUID payGroupId, List<String> componentCodes, String note, LocalDate validFrom,
            LocalDate validTo) {
    }

    public record RuleView(UUID id, UUID payGroupId, List<String> componentCodes, String note, LocalDate validFrom,
            LocalDate validTo, int version) {
    }

    private final NetScopeStore store;

    public NetScopeService(NetScopeStore store) {
        this.store = store;
    }

    @PayTransactional(readOnly = true)
    public List<RuleView> list() {
        return store.rules().stream().map(NetScopeService::view).toList();
    }

    @PayTransactional
    public RuleView create(RuleInput in) {
        Checked c = check(in);
        if (in.payGroupId() != null && !store.payGroupExists(in.payGroupId())) {
            throw ApiException.notFound("Pay group", in.payGroupId());
        }
        UUID id = store.insert(in.payGroupId(), c.codes(), c.note(), c.period().validFrom(), c.period().validTo());
        return view(store.rule(id).orElseThrow());
    }

    /** Codes, note and dates; the pay group never changes. */
    @PayTransactional
    public RuleView update(UUID id, RuleInput in, int version) {
        RuleRow current = store.rule(id).orElseThrow(() -> ApiException.notFound("Net scope rule", id));
        Checked c = check(in);
        if (!store.update(current.id(), c.codes(), c.note(), c.period().validFrom(), c.period().validTo(), version)) {
            throw ApiException.conflict("stale-version", "The net scope rule was changed by someone else; reload it");
        }
        return view(store.rule(id).orElseThrow());
    }

    @PayTransactional
    public void delete(UUID id, int version) {
        store.rule(id).orElseThrow(() -> ApiException.notFound("Net scope rule", id));
        if (!store.delete(id, version)) {
            throw ApiException.conflict("stale-version", "The net scope rule was changed by someone else; reload it");
        }
    }

    /**
     * The scope of the employment on {@code asOf} (the period end), or empty for the fixed Phase 1 scope. Runs in the
     * caller's transaction (assembler of the run snapshot / simulation).
     */
    public Optional<NetScope> resolve(UUID payGroupId, UUID employmentId, LocalDate asOf) {
        Optional<List<String>> own = store.employeeScope(employmentId, asOf);
        if (own.isPresent()) {
            return Optional.of(new NetScope(Set.copyOf(normalise(own.get())), SALARY_RECORD));
        }
        return store.ruleInForce(payGroupId, asOf).map(r -> new NetScope(Set.copyOf(r.componentCodes()),
                r.payGroupId() == null ? TENANT : PAY_GROUP));
    }

    /** People's per-employee scope as a list of component codes (People's SalaryChanged.netGuaranteedScope). */
    public static NetScope explicit(List<String> codes) {
        return codes == null || codes.isEmpty() ? null : new NetScope(Set.copyOf(normalise(codes)), SALARY_RECORD);
    }

    private record Checked(List<String> codes, String note, EffectivePeriod period) {
    }

    private Checked check(RuleInput in) {
        if (in == null || in.componentCodes() == null) {
            throw ApiException.unprocessable("net-scope-codes-required", "The component codes are required (an empty"
                    + " list = only the base salary is guaranteed net)");
        }
        List<String> codes = normalise(in.componentCodes());
        if (!codes.isEmpty()) {
            Set<String> unknown = new TreeSet<>(codes);
            store.knownComponents(codes).forEach(unknown::remove);
            if (!unknown.isEmpty()) {
                throw ApiException.unprocessable("net-scope-unknown-component", "Unknown pay component(s): "
                        + String.join(", ", unknown), Map.of("codes", List.copyOf(unknown)));
            }
        }
        String note = in.note() == null || in.note().isBlank() ? null : in.note().strip();
        if (note != null && note.length() > 500) {
            throw ApiException.unprocessable("note-too-long", "The note has at most 500 characters");
        }
        return new Checked(codes, note, new EffectivePeriod(in.validFrom(), in.validTo()));
    }

    static List<String> normalise(List<String> codes) {
        Set<String> out = new LinkedHashSet<>();
        for (String c : codes) {
            if (c != null && !c.isBlank()) {
                out.add(c.strip().toUpperCase(Locale.ROOT));
            }
        }
        if (out.size() > 200) {
            throw ApiException.unprocessable("net-scope-too-many", "At most 200 component codes");
        }
        return new ArrayList<>(out);
    }

    private static RuleView view(RuleRow r) {
        return new RuleView(r.id(), r.payGroupId(), r.componentCodes(), r.note(), r.validFrom(), r.validTo(),
                r.version());
    }
}
