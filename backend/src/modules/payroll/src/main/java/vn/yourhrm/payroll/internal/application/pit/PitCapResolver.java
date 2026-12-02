package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.FlagsView;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.pit.PitCapKeys;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption;
import vn.yourhrm.payroll.internal.domain.pit.PitExemptions;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.legal.LegalParameters.Value;

/**
 * Resolves the PIT exemption cap of a component version as of a date (BR-PAY-003, US-PAY-012): reads
 * {@code pit_cap_param_key} through the Legal Parameter Service port ({@link LegalParameters}, ADR-0010) and combines it
 * with {@code pit_cap_amount} by the rule of {@link PitExemptions} (the lower of the two).
 *
 * <p>Fails closed: a key the pack does not define on that date (or no LPS at all) is 422
 * {@code legal-parameter-missing}; a value that is not a usable number is 422 {@code legal-parameter-invalid}. There
 * is never a fallback constant.
 *
 * <p>Not the run snapshot (US-PAY-024): the run will freeze the resolved values in
 * {@code pay.run_config_snapshot.payload}; {@link Resolved} carries the pack id / version / override stamp for that.
 */
@Service
public class PitCapResolver {

    /**
     * A resolved exemption and where its cap came from.
     *
     * @param rule          what the splitter applies
     * @param capKey        the LPS key read, or null
     * @param legalValue    its value as of {@code asOf}, or null
     * @param companyAmount the company-policy cap, or null
     * @param capSource     LEGAL, COMPANY, LOWER_OF_LEGAL_AND_COMPANY or TAXABLE_SHARE (housing); null when no cap
     * @param packId        the legal pack of the value, or null
     * @param packVersion   its version, or null
     * @param overridden    whether a tenant override supplied the value, or null
     */
    public record Resolved(PitExemption rule, String capKey, BigDecimal legalValue, BigDecimal companyAmount,
            String capSource, UUID packId, Long packVersion, Boolean overridden) {
    }

    private final ObjectProvider<LegalParameters> legalParameters;

    public PitCapResolver(ObjectProvider<LegalParameters> legalParameters) {
        this.legalParameters = legalParameters;
    }

    /** The exemption of a version's PIT flags as of {@code asOf} for {@code scope}. */
    public Resolved resolve(FlagsView flags, Scope scope, LocalDate asOf) {
        PitTreatment treatment = PitTreatment.parse(flags.pitTreatment());
        PitCapPeriod period = flags.pitCapPeriod() == null ? null : PitCapPeriod.parse(flags.pitCapPeriod());
        return resolve(treatment, flags.pitCapParamKey(), flags.pitCapAmount(), period, scope, asOf);
    }

    public Resolved resolve(PitTreatment treatment, String capKey, BigDecimal companyAmount, PitCapPeriod period,
            Scope scope, LocalDate asOf) {
        if (treatment != PitTreatment.PARTIAL_EXEMPT) {
            return new Resolved(PitExemptions.of(treatment, null, null, null, null), null, null, null, null, null,
                    null, null);
        }
        if (asOf == null) {
            throw ApiException.unprocessable("date-required", "The period date is required to resolve a PIT cap");
        }
        Value value = capKey == null ? null : read(capKey, scope, asOf);
        BigDecimal legal = value == null ? null : decimal(capKey, value);
        PitExemption rule = PitExemptions.of(treatment, capKey, legal, companyAmount, period);
        String source = PitCapKeys.isTaxableShareKey(capKey) ? "TAXABLE_SHARE"
                : capKey == null ? "COMPANY" : companyAmount == null ? "LEGAL" : "LOWER_OF_LEGAL_AND_COMPANY";
        return new Resolved(rule, capKey, legal, companyAmount, source, value == null ? null : value.packId(),
                value == null ? null : value.packVersion(), value == null ? null : value.overridden());
    }

    /** Whether {@code key} is defined on {@code asOf} (used to warn when presets are created). */
    public boolean defined(String key, Scope scope, LocalDate asOf) {
        return lookup(key, scope, asOf).isPresent();
    }

    private Value read(String key, Scope scope, LocalDate asOf) {
        return lookup(key, scope, asOf).orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing",
                "Legal parameter " + key + " is not defined on " + asOf + " in the published legal pack; the PIT"
                        + " exemption cannot be resolved", Map.of("key", key, "asOf", asOf.toString())));
    }

    private Optional<Value> lookup(String key, Scope scope, LocalDate asOf) {
        LegalParameters lps = legalParameters.getIfAvailable();
        return lps == null ? Optional.empty() : lps.value(key, scope == null ? Scope.tenant() : scope, asOf);
    }

    private static BigDecimal decimal(String key, Value v) {
        if (!(v.value() instanceof Number) && !(v.value() instanceof String)) {
            throw PitExemptions.invalidLegal(key, v.value(), "a number");
        }
        try {
            return v.asDecimal();
        } catch (NumberFormatException e) {
            throw PitExemptions.invalidLegal(key, v.value(), "a number");
        }
    }
}
