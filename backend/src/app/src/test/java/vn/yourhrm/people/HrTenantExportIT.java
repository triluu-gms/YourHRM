package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * P2C (BR-SAAS-018, D-dev2-02): People supplies the clear values of the encrypted {@code hr} columns to the tenant
 * export, only for rows of the bound tenant, and every {@code *_enc} column of {@code hr} has a contributor.
 */
class HrTenantExportIT extends EmploymentTestSupport {

    @Autowired
    List<TenantExportContributor> contributors;

    TenantExportContributor of(String table) {
        return contributors.stream().filter(c -> c.table().equals(table)).findFirst().orElseThrow();
    }

    @Test
    void theNationalIdOfAHiredPersonIsExportedInClearForItsTenantOnly() throws Exception {
        World w = employmentWorld("hr-export");
        UUID emp = hireApproved(w, hireBody(newPerson("001095000777"), w.le(), w.unit().id(), w.location(),
                TODAY.minusDays(1), 10_000_000));
        UUID person = ADMIN.queryForObject("select person_id from hr.employment where id = ?", UUID.class, emp);
        Map<UUID, Map<String, Object>> v = TenantContext.callWith(
                new TenantContext(w.tenant(), null, null, "export", null),
                () -> of("hr.person").values(w.tenant(), List.of(person)));
        assertThat(v.get(person)).containsEntry("national_id_enc", "001095000777");

        World other = employmentWorld("hr-export-other");
        Map<UUID, Map<String, Object>> none = TenantContext.callWith(
                new TenantContext(other.tenant(), null, null, "export", null),
                () -> of("hr.person").values(other.tenant(), List.of(person)));
        assertThat(none).isEmpty();
    }

    @Test
    void everyEncryptedHrColumnHasAContributor() {
        List<String> encrypted = ADMIN.queryForList("""
                select table_schema || '.' || table_name || '.' || column_name from information_schema.columns
                 where table_schema = 'hr' and column_name like '%\\_enc' and table_name not like 'v\\_%'
                 order by 1""", String.class);
        assertThat(encrypted).isNotEmpty();
        for (String c : encrypted) {
            int dot = c.lastIndexOf('.');
            String table = c.substring(0, dot);
            String column = c.substring(dot + 1);
            assertThat(contributors.stream().anyMatch(x -> x.table().equals(table) && x.columns().contains(column)))
                    .as(c).isTrue();
        }
    }
}
