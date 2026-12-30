package vn.yourhrm.core.internal.application;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.internal.infra.EnvelopeCipher;
import vn.yourhrm.saas.api.TenantExportContributor;

/**
 * CORE-P2C-15 (BR-SAAS-018, D-dev2-02, SAAS-P2C-01/02): the clear values of the encrypted {@code core} columns the
 * platform export cannot read, so the tenant gets all of its Core data back at offboarding:
 * <ul>
 * <li>{@code core.legal_entity_bank_account.account_no_enc}: the payer account number, opened with the tenant key;</li>
 * <li>{@code core.custom_field_value.value_enc}: P3 custom-field values, opened with the data subject's key (or the
 * tenant key for organisation records); a crypto-shredded subject gives null.</li>
 * </ul>
 * {@code core.import_row.payload_enc} is not exported by design: transient import staging, purged 30 days after the
 * commit (reason {@code TRANSIENT_STAGING}, decision CORE-P2C-15).
 * P2C2-INTEGRATE (R2-Dev2): declare it through the exclusion SPI of {@link TenantExportContributor}
 * ({@code excludedColumns()}: {@code payload_enc -> TRANSIENT_STAGING}) once that SPI is merged; it is not on this
 * branch yet. Values never reach logs, events or exceptions.
 */
final class CoreTenantExportContributors {

    private CoreTenantExportContributors() {
    }

    @Component("coreLegalEntityBankAccountExportContributor")
    static class LegalEntityBankAccounts implements TenantExportContributor {

        private final JdbcClient jdbc;
        private final EnvelopeCipher cipher;

        LegalEntityBankAccounts(JdbcClient jdbc, EnvelopeCipher cipher) {
            this.jdbc = jdbc;
            this.cipher = cipher;
        }

        @Override
        public String table() {
            return "core.legal_entity_bank_account";
        }

        @Override
        public Set<String> columns() {
            return Set.of("account_no_enc");
        }

        @Override
        @Transactional(readOnly = true)
        public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
            Map<UUID, Map<String, Object>> out = new HashMap<>();
            if (rowIds.isEmpty()) {
                return out;
            }
            record Row(UUID id, byte[] enc) {
            }
            List<Row> rows = jdbc.sql("""
                            select id, account_no_enc from core.legal_entity_bank_account
                             where tenant_id = :t and id in (:ids)""")
                    .param("t", tenantId).param("ids", List.copyOf(rowIds))
                    .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getBytes(2))).list();
            for (Row r : rows) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("account_no_enc", r.enc() == null || r.enc().length == 0 ? null
                        : cipher.open(tenantId, LegalEntityBankAccountService.context(r.id()), r.enc()));
                out.put(r.id(), m);
            }
            return out;
        }
    }

    @Component("coreCustomFieldValueExportContributor")
    static class CustomFieldValues implements TenantExportContributor {

        private final JdbcClient jdbc;
        private final CustomFieldService customFields;

        CustomFieldValues(JdbcClient jdbc, CustomFieldService customFields) {
            this.jdbc = jdbc;
            this.customFields = customFields;
        }

        @Override
        public String table() {
            return "core.custom_field_value";
        }

        @Override
        public Set<String> columns() {
            return Set.of("value_enc");
        }

        @Override
        @Transactional(readOnly = true)
        public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
            Map<UUID, Map<String, Object>> out = new HashMap<>();
            if (rowIds.isEmpty()) {
                return out;
            }
            record Row(UUID id, UUID defId, String schema, String table, UUID target, byte[] enc) {
            }
            List<Row> rows = jdbc.sql("""
                            select id, custom_field_def_id, target_schema, target_table, target_id, value_enc
                              from core.custom_field_value where tenant_id = :t and id in (:ids)""")
                    .param("t", tenantId).param("ids", List.copyOf(rowIds))
                    .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getBytes(6)))
                    .list();
            for (Row r : rows) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("value_enc", customFields.openForExport(r.defId(), r.schema(), r.table(), r.target(), r.enc()));
                out.put(r.id(), m);
            }
            return out;
        }
    }
}
