package vn.yourhrm.people.internal.infra.export;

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
import vn.yourhrm.saas.api.TenantExportContributor;

/**
 * People columns stored in clear but classified {@code pii:P3} (sensitive: they may reveal health or pregnancy), which
 * the platform export therefore does not read itself (BR-SAAS-018; added by R2-Dev2 so the export can be complete,
 * P2C2-INTEGRATE): {@code hr.special_status.status_type} and {@code hr.ext_att_absence.absence_type_code} /
 * {@code is_protective}. The values are the tenant's own data, read in the tenant's People transaction (RLS) and
 * written as they are; the archive itself is encrypted.
 */
@Configuration(proxyBeanMethods = false)
class HrPlainP3ExportContributors {

    @Bean
    TenantExportContributor hrSpecialStatusTypeExportContributor(HrDb db,
            @Qualifier(HrDb.TX) PlatformTransactionManager hrTm) {
        return new Plain("hr.special_status", List.of("status_type"), db, hrTm);
    }

    @Bean
    TenantExportContributor hrExtAbsenceExportContributor(HrDb db,
            @Qualifier(HrDb.TX) PlatformTransactionManager hrTm) {
        return new Plain("hr.ext_att_absence", List.of("absence_type_code", "is_protective"), db, hrTm);
    }

    /** Reads the listed clear columns of the asked rows (column names are constants of this class, never input). */
    static final class Plain implements TenantExportContributor {

        private final String table;
        private final List<String> columns;
        private final HrDb db;
        private final TransactionTemplate tx;

        Plain(String table, List<String> columns, HrDb db, PlatformTransactionManager hrTm) {
            this.table = table;
            this.columns = columns;
            this.db = db;
            this.tx = new TransactionTemplate(hrTm);
            this.tx.setReadOnly(true);
        }

        @Override
        public String table() {
            return table;
        }

        @Override
        public Set<String> columns() {
            return Set.copyOf(columns);
        }

        @Override
        public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
            Map<UUID, Map<String, Object>> out = new LinkedHashMap<>();
            if (rowIds.isEmpty()) {
                return out;
            }
            tx.executeWithoutResult(st -> db.jdbc().sql("select id, " + String.join(", ", columns) + " from " + table
                            + " where tenant_id = :t and id in (:ids)")
                    .param("t", tenantId).param("ids", rowIds)
                    .query(rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        for (String c : columns) {
                            m.put(c, rs.getObject(c));
                        }
                        out.put(rs.getObject("id", UUID.class), m);
                    }));
            return out;
        }
    }
}
