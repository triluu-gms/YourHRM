package vn.yourhrm.payroll.internal.infra.fx;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.fx.FxRules.Applied;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code pay.fx_policy} and {@code pay.fx_conversion} (BR-PAY-013), inside the caller's transaction. */
@Component
public class FxStore {

    public record PolicyRow(UUID id, UUID legalEntityId, String rateType, String rateDateRule, LocalDate validFrom,
            LocalDate validTo, int version) {
    }

    public record ConversionRow(UUID employmentId, int calcSeq, Applied applied) {
    }

    private static final String POLICY = """
            select id, legal_entity_id, rate_type, rate_date_rule, valid_from, valid_to, version from pay.fx_policy
            """;

    private final PayDb db;

    public FxStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    public List<PolicyRow> policies() {
        return db.jdbc().sql(POLICY + " where tenant_id = :t order by legal_entity_id nulls first, valid_from")
                .param("t", tenant()).query(FxStore::policy).list();
    }

    public Optional<PolicyRow> policy(UUID id) {
        return db.jdbc().sql(POLICY + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(FxStore::policy).optional();
    }

    /** The legal entity's policy in force on {@code asOf}, else the tenant-wide one. */
    public Optional<PolicyRow> policyInForce(UUID legalEntityId, LocalDate asOf) {
        return db.jdbc().sql(POLICY + """
                         where tenant_id = :t and (legal_entity_id = :le or legal_entity_id is null)
                           and valid_from <= :d and (valid_to is null or valid_to > :d)
                         order by legal_entity_id nulls last limit 1""")
                .param("t", tenant()).param("le", legalEntityId).param("d", asOf).query(FxStore::policy).optional();
    }

    public UUID insertPolicy(UUID legalEntityId, String rateType, String rule, LocalDate from, LocalDate to) {
        UUID id = Ids.newId();
        overlapSafe(() -> db.jdbc().sql("""
                        insert into pay.fx_policy (tenant_id, id, legal_entity_id, rate_type, rate_date_rule,
                               valid_from, valid_to, created_by, updated_by)
                        values (:t, :id, :le, :type, :rule, :from, :to, :by, :by)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("type", rateType)
                .param("rule", rule).param("from", from).param("to", to).param("by", actor()).update());
        return id;
    }

    public boolean updatePolicy(UUID id, String rateType, String rule, LocalDate from, LocalDate to, int version) {
        return overlapSafe(() -> db.jdbc().sql("""
                        update pay.fx_policy set rate_type = :type, rate_date_rule = :rule, valid_from = :from,
                               valid_to = :to, updated_by = :by, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("type", rateType).param("rule", rule).param("from", from).param("to", to)
                .param("by", actor()).param("t", tenant()).param("id", id).param("v", version).update()) == 1;
    }

    public boolean deletePolicy(UUID id, int version) {
        return db.jdbc().sql("delete from pay.fx_policy where tenant_id = :t and id = :id and version = :v")
                .param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    /** Replaces the conversions of one employment of a run by those of calculation {@code calcSeq}. */
    public void replaceConversions(UUID runId, UUID employmentId, int calcSeq, List<Applied> applied) {
        db.jdbc().sql("delete from pay.fx_conversion where tenant_id = :t and run_id = :r and employment_id = :e")
                .param("t", tenant()).param("r", runId).param("e", employmentId).update();
        for (Applied a : applied) {
            db.jdbc().sql("""
                            insert into pay.fx_conversion (tenant_id, id, run_id, employment_id, calc_seq,
                                   salary_record_id, from_currency, to_currency, rate_type, rate_date_rule,
                                   asked_date, rate_date, rate, source, tenant_override, default_policy)
                            values (:t, :id, :r, :e, :seq, :rec, :from, :to, :type, :rule, :asked, :rd, :rate,
                                    :src, :ovr, :dflt)
                            on conflict (tenant_id, run_id, employment_id, salary_record_id) do nothing""")
                    .param("t", tenant()).param("id", Ids.newId()).param("r", runId).param("e", employmentId)
                    .param("seq", calcSeq).param("rec", a.salaryRecordId()).param("from", a.fromCurrency())
                    .param("to", a.toCurrency()).param("type", a.rateType()).param("rule", a.rateDateRule())
                    .param("asked", a.askedDate()).param("rd", a.rateDate()).param("rate", a.rate())
                    .param("src", a.source()).param("ovr", a.tenantOverride())
                    .param("dflt", a.defaultPolicy()).update();
        }
    }

    public List<ConversionRow> conversions(UUID runId) {
        return db.jdbc().sql("""
                        select employment_id, calc_seq, salary_record_id, from_currency, to_currency, rate_type,
                               rate_date_rule, asked_date, rate_date, rate, source, tenant_override, default_policy
                          from pay.fx_conversion where tenant_id = :t and run_id = :r
                         order by employment_id, salary_record_id""")
                .param("t", tenant()).param("r", runId)
                .query((rs, n) -> new ConversionRow(rs.getObject("employment_id", UUID.class), rs.getInt("calc_seq"),
                        new Applied(rs.getObject("salary_record_id", UUID.class), rs.getString("from_currency"),
                                rs.getString("to_currency"), rs.getString("rate_type"),
                                rs.getString("rate_date_rule"), rs.getObject("asked_date", LocalDate.class),
                                rs.getObject("rate_date", LocalDate.class), rs.getBigDecimal("rate"),
                                rs.getString("source"), rs.getBoolean("tenant_override"),
                                rs.getBoolean("default_policy"))))
                .list();
    }

    private static PolicyRow policy(ResultSet rs, int n) throws SQLException {
        return new PolicyRow(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("rate_type"), rs.getString("rate_date_rule"),
                rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class),
                rs.getInt("version"));
    }

    private int overlapSafe(java.util.function.IntSupplier write) {
        try {
            return write.getAsInt();
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMessage()).contains("fx_policy_ex")) {
                throw ApiException.conflict("fx-policy-overlap", "Another exchange rate policy of the same legal"
                        + " entity (or tenant-wide) is in force in the same period");
            }
            throw e;
        }
    }
}
