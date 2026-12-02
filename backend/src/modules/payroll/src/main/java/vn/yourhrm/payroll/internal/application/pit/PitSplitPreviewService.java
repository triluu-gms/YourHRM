package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.ComponentView;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.VersionView;
import vn.yourhrm.payroll.internal.application.pit.PitCapResolver.Resolved;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.AmountCap;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.TaxableShareOfOtherIncome;
import vn.yourhrm.payroll.internal.domain.pit.PitSplit;
import vn.yourhrm.payroll.internal.domain.pit.PitSplitter;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;

/**
 * What-if PIT split of one component (BR-PAY-003, US-PAY-012) for an amount, a period date and the exempt amount
 * already used in the cap period. Nothing is stored: there are no runs nor YTD balances yet, so the caller supplies
 * {@code usedInPeriod} (and the other taxable income for housing).
 */
@Service
public class PitSplitPreviewService {

    /** The preview: the version used, the resolved cap and the split. */
    public record Preview(UUID componentId, String componentCode, UUID versionId, String versionStatus,
            LocalDate periodDate, String pitTreatment, String capKind, BigDecimal cap, String capPeriod,
            BigDecimal maxTaxablePct, String capSource, String capKey, BigDecimal legalValue,
            BigDecimal companyAmount, UUID legalPackId, Long legalPackVersion, Boolean legalOverridden,
            BigDecimal amount, BigDecimal exempt, BigDecimal taxable, BigDecimal capRemainingBefore,
            BigDecimal usedInPeriodAfter, BigDecimal taxableLimit) {
    }

    private final ComponentCatalogueService catalogue;
    private final PitCapResolver resolver;

    public PitSplitPreviewService(ComponentCatalogueService catalogue, PitCapResolver resolver) {
        this.catalogue = catalogue;
        this.resolver = resolver;
    }

    /**
     * @param versionId a specific version (e.g. a DRAFT under review); null = the ACTIVE version in force on
     *                  {@code periodDate}
     */
    @PayTransactional(readOnly = true)
    public Preview preview(UUID componentId, UUID versionId, LocalDate periodDate, BigDecimal amount,
            BigDecimal usedInPeriod, BigDecimal otherTaxableIncome, UUID legalEntityId) {
        if (periodDate == null) {
            throw ApiException.unprocessable("date-required", "The period date is required");
        }
        ComponentView c = catalogue.get(componentId);
        VersionView v = versionId == null ? catalogue.inForce(componentId, periodDate)
                : catalogue.version(componentId, versionId);
        Resolved r = resolver.resolve(v.flags(), new Scope(legalEntityId, null), periodDate);
        PitSplit s = PitSplitter.split(r.rule(), amount, usedInPeriod, otherTaxableIncome);
        PitExemption rule = r.rule();
        String kind = switch (rule) {
            case PitExemption.FullyTaxable t -> "NONE";
            case PitExemption.FullyExempt e -> "NONE";
            case AmountCap a -> "AMOUNT";
            case TaxableShareOfOtherIncome h -> "TAXABLE_SHARE_OF_OTHER_INCOME";
        };
        BigDecimal cap = rule instanceof AmountCap a ? a.cap() : null;
        String capPeriod = rule instanceof AmountCap a ? a.period().name()
                : rule instanceof TaxableShareOfOtherIncome ? "MONTH" : null;
        BigDecimal pct = rule instanceof TaxableShareOfOtherIncome h ? h.maxTaxablePct() : null;
        return new Preview(c.id(), c.code(), v.id(), v.status(), periodDate, v.flags().pitTreatment(), kind, cap,
                capPeriod, pct, r.capSource(), r.capKey(), r.legalValue(), r.companyAmount(), r.packId(),
                r.packVersion(), r.overridden(), s.amount(), s.exempt(), s.taxable(), s.capRemainingBefore(),
                s.usedInPeriodAfter(), s.taxableLimit());
    }
}
