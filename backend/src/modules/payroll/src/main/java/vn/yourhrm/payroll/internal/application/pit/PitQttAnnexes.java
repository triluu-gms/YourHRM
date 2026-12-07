package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.DependantClaim;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.pit.CasualStore;
import vn.yourhrm.payroll.internal.infra.pit.PitFinalisationStore;
import vn.yourhrm.payroll.internal.infra.pit.PitFinalisationStore.Line;
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.payroll.internal.infra.pit.PitStore.Opening;
import vn.yourhrm.payroll.internal.infra.pit.PitStore.Withholding;

/**
 * The annex lines of the 05/QTT-TNCN that are not recalculated (US-PAY-081, {@code [verify-legal]}), rebuilt with every
 * calculation of a finalisation next to the 05-1 lines of the authorised employees (US-PAY-080):
 * <ul>
 * <li>05-1/BK-QTT-TNCN, employees who did not authorise: residents taxed progressively, with the year's taxable
 * income, compulsory insurance, family deduction (months with the self deduction, dependant-months), other deductions,
 * assessable income and tax withheld by the legal entity (frozen runs plus the opening balances of the months before
 * go-live, which are taken as resident / progressive);</li>
 * <li>05-2/BK-QTT-TNCN: income taxed at a flat rate (10% / 20%, or not withheld under a 08/CK-TNCN commitment): employees
 * with FLAT_10 / FLAT_20 / NONE rows, by residency, and the casual payees' APPROVED / PAID payments of the year
 * (FLAT_20 = non-resident);</li>
 * <li>05-3/BK-QTT-TNCN: the dependants of the authorised employees claimed in the year (registered months, the
 * relationship from People's event), identities read at export.</li>
 * </ul>
 * Employments that authorised are covered by their recalculated 05-1 line only.
 */
@Component
class PitQttAnnexes {

    static final String ANNEX_FLAT = "05_2";
    static final String ANNEX_DEPENDANTS = "05_3";

    private final PitFinalisationStore store;
    private final PitStore pit;
    private final CasualStore casual;
    private final ProjectionStore projections;
    private final JsonMapper json;

    PitQttAnnexes(PitFinalisationStore store, PitStore pit, CasualStore casual, ProjectionStore projections,
            JsonMapper json) {
        this.store = store;
        this.pit = pit;
        this.casual = casual;
        this.projections = projections;
        this.json = json;
    }

    /** Agg of one employment in one annex. */
    private static final class Agg {
        UUID personId;
        boolean nonResident;
        BigDecimal taxable = BigDecimal.ZERO;
        BigDecimal insurance = BigDecimal.ZERO;
        BigDecimal family = BigDecimal.ZERO;
        BigDecimal other = BigDecimal.ZERO;
        BigDecimal withheld = BigDecimal.ZERO;
        final Map<LocalDate, BigDecimal> assessable = new TreeMap<>();
        final Set<LocalDate> selfMonths = new TreeSet<>();
        final Map<LocalDate, Integer> dependants = new TreeMap<>();
        final Set<String> methods = new TreeSet<>();
        boolean opening;
    }

    /** Rebuilds the derived lines of the finalisation; {@code authorised}: the employments with a recalculated line. */
    void rebuild(UUID finalisationId, UUID legalEntityId, int year, Set<UUID> authorised) {
        store.deleteDerivedLines(finalisationId);
        LocalDate jan = LocalDate.of(year, 1, 1);
        Map<UUID, Agg> progressive = new LinkedHashMap<>();
        Map<String, Agg> flat = new LinkedHashMap<>();
        for (Withholding w : pit.ofLegalEntity(legalEntityId, jan, jan.plusYears(1))) {
            if (authorised.contains(w.employmentId())) {
                continue;
            }
            boolean nonResident = "NON_RESIDENT".equals(w.residency());
            Agg a = !nonResident && "PROGRESSIVE".equals(w.method())
                    ? progressive.computeIfAbsent(w.employmentId(), k -> new Agg())
                    : flat.computeIfAbsent(w.employmentId() + "|" + nonResident, k -> new Agg());
            a.personId = w.personId();
            a.nonResident = nonResident;
            a.methods.add(w.method());
            a.taxable = a.taxable.add(nz(w.taxable()));
            a.insurance = a.insurance.add(nz(w.siDeduction()));
            a.family = a.family.add(nz(w.selfDeduction())).add(nz(w.dependantDeduction()));
            a.other = a.other.add(nz(w.otherDeduction()));
            a.withheld = a.withheld.add(nz(w.pit()));
            a.assessable.put(w.taxMonth(), nz(w.assessable())); // month-cumulative: the month's last run
            if (nz(w.selfDeduction()).signum() > 0) {
                a.selfMonths.add(w.taxMonth());
            }
            if (w.familyApplied()) {
                a.dependants.merge(w.taxMonth(), w.dependants(), Math::max);
            }
        }
        for (Opening o : pit.openingOfLegalEntityYear(legalEntityId, year)) {
            if (authorised.contains(o.employmentId())) {
                continue;
            }
            Agg a = progressive.computeIfAbsent(o.employmentId(), k -> new Agg());
            a.opening = true;
            BigDecimal x = nz(o.amount());
            switch (o.code()) {
                case "TAXABLE" -> a.taxable = a.taxable.add(x);
                case "SI_EE", "HI_EE", "UI_EE" -> a.insurance = a.insurance.add(x);
                case "FAMILY_DEDUCTION" -> {
                    a.family = a.family.add(x);
                    if (x.signum() > 0) {
                        a.selfMonths.add(o.month());
                    }
                }
                case "OTHER_DEDUCTION" -> a.other = a.other.add(x);
                case "ASSESSABLE" -> a.assessable.merge(o.month(), x, BigDecimal::add);
                case "PIT_WITHHELD" -> a.withheld = a.withheld.add(x);
                default -> {
                }
            }
        }
        for (Map.Entry<UUID, Agg> e : progressive.entrySet()) {
            Agg a = e.getValue();
            UUID person = a.personId != null ? a.personId
                    : projections.profile(e.getKey()).map(ProfileRow::personId).orElse(null);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("nonResident", false);
            detail.put("openingMonths", a.opening);
            store.insertLine(new Line(null, finalisationId, PitFinalisationService.ANNEX_RESIDENT, e.getKey(), person,
                    null, false, a.taxable, sum(a.assessable.values()), a.family, a.selfMonths.size(),
                    a.dependants.values().stream().mapToInt(Integer::intValue).sum(), a.insurance, a.other, null,
                    a.withheld, null, null, json.writeValueAsString(detail), "NONE", null, null, null, null));
        }
        for (Map.Entry<String, Agg> e : flat.entrySet()) {
            Agg a = e.getValue();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("nonResident", a.nonResident);
            detail.put("methods", List.copyOf(a.methods));
            store.insertLine(new Line(null, finalisationId, ANNEX_FLAT, UUID.fromString(e.getKey().split("\\|")[0]),
                    a.personId, null, false, a.taxable, null, null, 0, 0, a.insurance, a.other, null, a.withheld, null,
                    null, json.writeValueAsString(detail), "NONE", null, null, null, null));
        }
        Map<String, Agg> casualFlat = new LinkedHashMap<>();
        for (CasualStore.Payment p : casual.payments(null, legalEntityId, jan, jan.plusYears(1))) {
            if (!"APPROVED".equals(p.status()) && !"PAID".equals(p.status())) {
                continue;
            }
            boolean nonResident = "FLAT_20".equals(p.withholdingMethod());
            Agg a = casualFlat.computeIfAbsent(p.casualPayeeId() + "|" + nonResident, k -> new Agg());
            a.nonResident = nonResident;
            a.methods.add(p.withholdingMethod());
            a.taxable = a.taxable.add(nz(p.grossAmount()));
            a.withheld = a.withheld.add(nz(p.pitAmount()));
        }
        for (Map.Entry<String, Agg> e : casualFlat.entrySet()) {
            Agg a = e.getValue();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("nonResident", a.nonResident);
            detail.put("methods", List.copyOf(a.methods));
            store.insertLine(new Line(null, finalisationId, ANNEX_FLAT, null, null,
                    UUID.fromString(e.getKey().split("\\|")[0]), false, a.taxable, null, null, 0, 0, null, null, null,
                    a.withheld, null, null, json.writeValueAsString(detail), "NONE", null, null, null, null));
        }
        LocalDate dec = LocalDate.of(year, 12, 1);
        for (UUID employment : authorised) {
            for (DependantClaim c : projections.dependantClaims(employment, jan, dec)) {
                LocalDate from = c.fromMonth().isBefore(jan) ? jan : c.fromMonth();
                LocalDate to = c.toMonth() == null || c.toMonth().isAfter(dec) ? dec : c.toMonth();
                int months = (to.getYear() - from.getYear()) * 12 + to.getMonthValue() - from.getMonthValue() + 1;
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("dependantId", c.dependantId().toString());
                detail.put("fromMonth", from.toString().substring(0, 7));
                detail.put("toMonth", to.toString().substring(0, 7));
                detail.put("relationshipCode", c.relationshipCode());
                detail.put("reasonCode", c.reasonCode());
                store.insertLine(new Line(null, finalisationId, ANNEX_DEPENDANTS, employment, c.personId(), null,
                        true, null, null, null, 0, months, null, null, null, null, null, null,
                        json.writeValueAsString(detail), "NONE", null, null, null, null));
            }
        }
    }

    private static BigDecimal sum(java.util.Collection<BigDecimal> xs) {
        return xs.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
