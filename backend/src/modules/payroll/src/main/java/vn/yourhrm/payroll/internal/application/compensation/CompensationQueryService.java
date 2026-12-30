package vn.yourhrm.payroll.internal.application.compensation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService.BandView;
import vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService.ResolvedStep;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.CatalogueEntry;
import vn.yourhrm.payroll.internal.infra.PayTransactional;

/**
 * The read side of the compensation catalogue other modules use (IF-PAY-P-01 component codes, IF-PAY-P-02 pay scales
 * and bands; US-PAY-016): the contract allowances People salary records may name, the pay scales and steps, and the
 * pay band of a scale step or a grade. Always on (R2-18). Amounts are company pay data (P2): the read API needs
 * {@code pay.compensation.view}; the in-process SPI for People runs without a user permission check.
 */
@Service
public class CompensationQueryService {

    /** A contract allowance component with its version in force on the date. */
    public record AllowanceComponent(UUID id, String code, String nameVi, String nameEn, String type,
            BigDecimal defaultAmount, LocalDate versionFrom, LocalDate versionTo) {
    }

    /** A pay band as People checks it: from the scale step (amount = min = max), else from the grade band. */
    public record PayBand(BigDecimal min, BigDecimal max, String source) {
    }

    private final ComponentCatalogueService components;
    private final CompensationCatalogueService catalogue;

    public CompensationQueryService(ComponentCatalogueService components, CompensationCatalogueService catalogue) {
        this.components = components;
        this.catalogue = catalogue;
    }

    /** ACTIVE components flagged as contract allowances with an ACTIVE version in force on {@code asOf}. */
    @PayTransactional(readOnly = true)
    public List<AllowanceComponent> allowanceComponents(LocalDate asOf) {
        return components.asOf(asOf).stream()
                .filter(e -> e.component().contractAllowance() && "ACTIVE".equals(e.component().status())
                        && e.version() != null)
                .map(CompensationQueryService::allowance).toList();
    }

    @PayTransactional(readOnly = true)
    public boolean isAllowanceComponent(String code, LocalDate asOf) {
        String c = code == null ? null : code.strip().toUpperCase(Locale.ROOT);
        return allowanceComponents(asOf).stream().anyMatch(a -> a.code().equals(c));
    }

    /**
     * PAY-P2C-07 (IN-17): can a People expense type reimbursed through payroll name the code? An ACTIVE EARNING
     * component with an ACTIVE version in force on {@code asOf}, not engine-owned ({@code is_system}, e.g.
     * {@code ADVANCE_PAY}, {@code SI_ARREARS_RECOVERY}). Its PIT flag is not compared with the expense type's.
     */
    @PayTransactional(readOnly = true)
    public boolean isReimbursementComponent(String code, LocalDate asOf) {
        if (code == null || code.isBlank() || asOf == null) {
            return false;
        }
        String c = code.strip().toUpperCase(Locale.ROOT);
        return components.asOf(asOf).stream().anyMatch(e -> c.equals(e.component().code())
                && "EARNING".equals(e.component().type()) && !e.component().system()
                && "ACTIVE".equals(e.component().status()) && e.version() != null);
    }

    public boolean isPayScale(String payScaleCode, String stepCode, LocalDate asOf) {
        return catalogue.isPayScale(payScaleCode, stepCode, asOf);
    }

    /**
     * The band: a scale step resolves to its amount (both bounds); without a step, or a step without an amount, the
     * grade band (the legal entity's own, else the tenant-wide one).
     */
    @PayTransactional(readOnly = true)
    public Optional<PayBand> band(String payScaleCode, String stepCode, UUID gradeId, UUID legalEntityId,
            LocalDate asOf) {
        if (payScaleCode != null && stepCode != null) {
            Optional<ResolvedStep> step = catalogue.resolveStep(payScaleCode, stepCode, gradeId, asOf);
            if (step.isPresent() && step.get().amount() != null) {
                return Optional.of(new PayBand(step.get().amount(), step.get().amount(),
                        "pay scale " + step.get().payScaleCode() + " step " + step.get().stepCode()));
            }
        }
        if (gradeId == null) {
            return Optional.empty();
        }
        Optional<BandView> band = catalogue.bandOn(gradeId, legalEntityId, asOf);
        return band.map(b -> new PayBand(b.min(), b.max(), "grade band" + (b.legalEntityId() == null ? ""
                : " of the legal entity")));
    }

    private static AllowanceComponent allowance(CatalogueEntry e) {
        return new AllowanceComponent(e.component().id(), e.component().code(), e.component().nameVi(),
                e.component().nameEn(), e.component().type(), e.version().defaultAmount(), e.version().validFrom(),
                e.version().validTo());
    }
}
