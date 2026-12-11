package vn.yourhrm.people.internal.application.contract;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.Locations;
import vn.yourhrm.core.api.MasterData;
import vn.yourhrm.people.internal.application.contract.ContractRecords.ContractView;
import vn.yourhrm.people.internal.application.contract.LabourTerms.Allowance;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Completes the art. 21 terms of a contract from master data (BR-PPL-057, review Q2): the employee's address
 * (PERMANENT, else CURRENT, on the given date), the workplace (name of the primary assignment's location on the
 * contract start) and, when no pay term was entered, the salary record in force on the contract start (base amount,
 * GROSS / NET, currency and allowance components). Used to freeze the terms at signing and to preview a draft's
 * document. Runs in the caller's People transaction; no permission check (the caller decides what may be shown).
 */
@Component
public class ContractTermsSnapshot {

    private final HrDb db;
    private final Locations locations;
    private final MasterData masterData;

    public ContractTermsSnapshot(HrDb db, Locations locations, MasterData masterData) {
        this.db = db;
        this.locations = locations;
        this.masterData = masterData;
    }

    /** {@code c}'s terms completed from master data, as they would be frozen on {@code onDate}. */
    public LabourTerms complete(ContractView c, LocalDate onDate) {
        LabourTerms t = c.terms();
        Salary s = t.hasPay() ? null : salary(c.employmentId(), c.startDate()).orElse(null);
        return t.withDefaults(t.workplace() == null ? workplace(c.employmentId(), c.startDate()) : null,
                t.employeeAddress() == null ? address(c.personId(), onDate) : null,
                s == null ? null : s.payBasis(), s == null ? null : s.amount(), s == null ? null : s.currency(),
                s == null ? null : s.allowances());
    }

    /** "address line, commune, province" of the PERMANENT (else CURRENT) address valid on {@code onDate}. */
    String address(UUID personId, LocalDate onDate) {
        record Addr(String line, String commune, String province, String legacy) {
        }
        return db.jdbc().sql("""
                        select address_line, commune_code, province_code, legacy_address_text from hr.person_address
                         where tenant_id = :t and person_id = :p and address_type in ('PERMANENT','CURRENT')
                           and valid_during @> cast(:d as date)
                         order by (address_type = 'PERMANENT') desc limit 1""")
                .param("t", tenant()).param("p", personId).param("d", onDate)
                .query((rs, n) -> new Addr(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                .optional()
                .map(a -> {
                    List<String> parts = new ArrayList<>();
                    if (a.line() != null && !a.line().isBlank()) {
                        parts.add(a.line().trim());
                    }
                    unitName(a.commune()).ifPresent(parts::add);
                    unitName(a.province()).ifPresent(parts::add);
                    return parts.isEmpty() ? a.legacy() : String.join(", ", parts);
                })
                .filter(Objects::nonNull).orElse(null);
    }

    private Optional<String> unitName(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(masterData.adminUnit(code).map(MasterData.AdminUnit::nameVi).orElse(code));
    }

    /** Name of the location of the employment's primary assignment on {@code onDate} (current knowledge). */
    String workplace(UUID employmentId, LocalDate onDate) {
        UUID location = db.jdbc().sql("""
                        select location_id from hr.assignment
                         where tenant_id = :t and employment_id = :e and assignment_type = 'PRIMARY'
                           and superseded_at is null and location_id is not null
                         order by (valid_during @> cast(:d as date)) desc, valid_from desc limit 1""")
                .param("t", tenant()).param("e", employmentId).param("d", onDate)
                .query(UUID.class).optional().orElse(null);
        if (location == null) {
            return null;
        }
        return locations.versions(location).stream()
                .filter(v -> !v.validFrom().isAfter(onDate) && (v.validTo() == null || v.validTo().isAfter(onDate)))
                .reduce((a, b) -> b)
                .or(() -> locations.versions(location).stream().reduce((a, b) -> b))
                .map(Locations.Version::name).orElse(null);
    }

    record Salary(String payBasis, BigDecimal amount, String currency, List<Allowance> allowances) {
    }

    /** The salary-record version in force on {@code onDate} (current knowledge) with its allowance components. */
    Optional<Salary> salary(UUID employmentId, LocalDate onDate) {
        record Row(UUID id, String basis, BigDecimal amount, String currency) {
        }
        return db.jdbc().sql("""
                        select id, pay_basis, base_salary_amount, currency_code from hr.salary_record
                         where tenant_id = :t and employment_id = :e and superseded_at is null
                           and valid_during @> cast(:d as date)
                         order by valid_from desc limit 1""")
                .param("t", tenant()).param("e", employmentId).param("d", onDate)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3),
                        rs.getString(4)))
                .optional()
                .map(r -> new Salary(r.basis(), r.amount(), r.currency(), db.jdbc().sql("""
                                select component_code, amount from hr.salary_record_allowance
                                 where tenant_id = :t and salary_record_id = :s order by component_code""")
                        .param("t", tenant()).param("s", r.id())
                        .query((rs, n) -> new Allowance(rs.getString(1), rs.getBigDecimal(2))).list()));
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
