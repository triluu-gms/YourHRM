package vn.yourhrm.people.internal.infra.export;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.PiiCipher;
import vn.yourhrm.people.internal.infra.PiiCipher.Subject;
import vn.yourhrm.saas.api.TenantExportContributor;

/**
 * People's {@link TenantExportContributor}s (P2C, BR-SAAS-018 / D-dev2-02, NFR-PPL-006): the clear values of every
 * encrypted {@code hr} column, so the tenant's offboarding export is complete. One contributor per table with
 * {@code *_enc} columns; each value is decrypted with the subject key of its owner (the person, or the family member
 * for {@code hr.family_member}) and the AAD name the writer used. A value whose subject key was destroyed
 * (crypto-shredded person, D9) is exported as null. Each page runs in its own read-only People transaction in the
 * tenant's context. Values never reach logs or exceptions.
 */
@Configuration(proxyBeanMethods = false)
class HrTenantExportContributors {

    /**
     * One table: {@code select} returns {@code id}, {@code subject_id}, {@code kv} and the {@code *_enc} columns of
     * {@code columns} for {@code :t} / {@code :ids}; {@code aad} maps an {@code *_enc} column to its cipher column name.
     */
    record Spec(String table, boolean familyMember, String select, Map<String, String> aad) {
    }

    static final List<Spec> SPECS = List.of(
            new Spec("hr.person", false, """
                    select x.id, x.id as subject_id, x.subject_key_version as kv, x.national_id_enc, x.tax_code_enc,
                           x.si_number_enc, x.hi_card_no_enc, x.ethnicity_enc, x.religion_enc
                      from hr.person x where x.tenant_id = :t and x.id in (:ids)""",
                    ordered("national_id_enc", "national_id", "tax_code_enc", "tax_code", "si_number_enc", "si_number",
                            "hi_card_no_enc", "hi_card_no", "ethnicity_enc", "ethnicity", "religion_enc", "religion")),
            new Spec("hr.person_identity_doc", false, """
                    select x.id, x.person_id as subject_id, x.subject_key_version as kv, x.doc_no_enc
                      from hr.person_identity_doc x where x.tenant_id = :t and x.id in (:ids)""",
                    ordered("doc_no_enc", "doc_no")),
            new Spec("hr.family_member", true, """
                    select x.id, x.id as subject_id, x.subject_key_version as kv, x.national_id_enc, x.tax_code_enc
                      from hr.family_member x where x.tenant_id = :t and x.id in (:ids)""",
                    ordered("national_id_enc", "national_id", "tax_code_enc", "tax_code")),
            new Spec("hr.bank_account", false, """
                    select x.id, x.person_id as subject_id, p.subject_key_version as kv, x.account_no_enc
                      from hr.bank_account x join hr.person p on p.tenant_id = x.tenant_id and p.id = x.person_id
                     where x.tenant_id = :t and x.id in (:ids)""",
                    ordered("account_no_enc", "account_no")),
            new Spec("hr.special_status", false, """
                    select x.id, x.person_id as subject_id, p.subject_key_version as kv, x.detail_enc
                      from hr.special_status x join hr.person p on p.tenant_id = x.tenant_id and p.id = x.person_id
                     where x.tenant_id = :t and x.id in (:ids)""",
                    ordered("detail_enc", "detail")),
            new Spec("hr.personal_change_request", false, """
                    select x.id, x.person_id as subject_id, x.subject_key_version as kv, x.proposed_enc, x.previous_enc
                      from hr.personal_change_request x where x.tenant_id = :t and x.id in (:ids)""",
                    ordered("proposed_enc", "proposed", "previous_enc", "previous")),
            new Spec("hr.preboarding_item", false, """
                    select x.id, i.person_id as subject_id, x.subject_key_version as kv, x.value_enc
                      from hr.preboarding_item x
                      join hr.preboarding_invitation i on i.tenant_id = x.tenant_id and i.id = x.invitation_id
                     where x.tenant_id = :t and x.id in (:ids)""",
                    ordered("value_enc", "preboarding_value")));

    private static Map<String, String> ordered(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @Bean
    TenantExportContributor hrPersonExportContributor(HrDb db, PiiCipher cipher, @Qualifier(HrDb.TX) PlatformTransactionManager hrTm) {
        return new Contributor(SPECS.get(0), db, cipher, hrTm);
    }

    @Bean
    TenantExportContributor hrIdentityDocExportContributor(HrDb db, PiiCipher cipher, @Qualifier(HrDb.TX) PlatformTransactionManager hrTm) {
        return new Contributor(SPECS.get(1), db, cipher, hrTm);
    }

    @Bean
    TenantExportContributor hrFamilyMemberExportContributor(HrDb db, PiiCipher cipher, @Qualifier(HrDb.TX) PlatformTransactionManager hrTm) {
        return new Contributor(SPECS.get(2), db, cipher, hrTm);
    }

    @Bean
    TenantExportContributor hrBankAccountExportContributor(HrDb db, PiiCipher cipher, @Qualifier(HrDb.TX) PlatformTransactionManager hrTm) {
        return new Contributor(SPECS.get(3), db, cipher, hrTm);
    }

    @Bean
    TenantExportContributor hrSpecialStatusExportContributor(HrDb db, PiiCipher cipher, @Qualifier(HrDb.TX) PlatformTransactionManager hrTm) {
        return new Contributor(SPECS.get(4), db, cipher, hrTm);
    }

    @Bean
    TenantExportContributor hrChangeRequestExportContributor(HrDb db, PiiCipher cipher, @Qualifier(HrDb.TX) PlatformTransactionManager hrTm) {
        return new Contributor(SPECS.get(5), db, cipher, hrTm);
    }

    @Bean
    TenantExportContributor hrPreboardingItemExportContributor(HrDb db, PiiCipher cipher, @Qualifier(HrDb.TX) PlatformTransactionManager hrTm) {
        return new Contributor(SPECS.get(6), db, cipher, hrTm);
    }

    static final class Contributor implements TenantExportContributor {

        private final Spec spec;
        private final HrDb db;
        private final PiiCipher cipher;
        private final TransactionTemplate tx;

        Contributor(Spec spec, HrDb db, PiiCipher cipher, PlatformTransactionManager hrTm) {
            this.spec = spec;
            this.db = db;
            this.cipher = cipher;
            this.tx = new TransactionTemplate(hrTm);
            this.tx.setReadOnly(true);
        }

        @Override
        public String table() {
            return spec.table();
        }

        @Override
        public Set<String> columns() {
            return spec.aad().keySet();
        }

        @Override
        public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
            Map<UUID, Map<String, Object>> out = new LinkedHashMap<>();
            if (rowIds.isEmpty()) {
                return out;
            }
            tx.executeWithoutResult(s -> db.jdbc().sql(spec.select()).param("t", tenantId).param("ids", rowIds)
                    .query((ResultSet rs) -> {
                        out.put(rs.getObject("id", UUID.class), row(tenantId, rs));
                    }));
            return out;
        }

        private Map<String, Object> row(UUID tenantId, ResultSet rs) throws SQLException {
            UUID subjectId = rs.getObject("subject_id", UUID.class);
            Subject subject = spec.familyMember() ? Subject.familyMember(tenantId, subjectId)
                    : Subject.person(tenantId, subjectId);
            int kv = rs.getInt("kv");
            Map<String, Object> values = new LinkedHashMap<>();
            for (Map.Entry<String, String> c : spec.aad().entrySet()) {
                byte[] sealed = rs.getBytes(c.getKey());
                if (sealed == null) {
                    continue;
                }
                try {
                    values.put(c.getKey(), cipher.decrypt(subject, c.getValue(), sealed, kv));
                } catch (RuntimeException shredded) {
                    values.put(c.getKey(), null);
                }
            }
            return values;
        }

        @Override
        public String toString() {
            return "HrTenantExportContributor(" + spec.table() + ")";
        }
    }
}
