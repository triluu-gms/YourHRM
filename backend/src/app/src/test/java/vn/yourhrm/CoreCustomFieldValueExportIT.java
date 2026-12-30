package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.core.internal.infra.EnvelopeCipher;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.shared.common.crypto.SubjectKeys;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TenantExportContributorContract;
import vn.yourhrm.support.TestCustomFieldTargets;

/**
 * CORE-P2C-15: P3 custom-field values go to the tenant export in clear: subject-bound records with the person's key,
 * organisation records with the tenant key; a crypto-shredded person gives null.
 */
class CoreCustomFieldValueExportIT extends TenantExportContributorContract {

    @Autowired
    List<TenantExportContributor> contributors;

    @Autowired
    EnvelopeCipher cipher;

    @Autowired
    SubjectKeys subjectKeys;

    @Override
    protected TenantExportContributor contributor() {
        return contributors.stream().filter(c -> c.table().equals("core.custom_field_value")).findFirst()
                .orElseThrow();
    }

    private UUID definition(UUID tenant, String schema, String table, String code) {
        List<UUID> found = ADMIN.queryForList("""
                select id from core.custom_field_def where tenant_id = ? and target_schema = ? and target_table = ?
                   and field_code = ?""", UUID.class, tenant, schema, table, code);
        if (!found.isEmpty()) {
            return found.getFirst();
        }
        UUID def = Ids.newId();
        ADMIN.update("""
                insert into core.custom_field_def (tenant_id, id, target_schema, target_table, field_code, label_vi,
                       data_type, pii_class)
                values (?, ?, ?, ?, ?, 'Mã bí mật', 'TEXT', 'P3')""", tenant, def, schema, table, code);
        return def;
    }

    private UUID value(UUID tenant, UUID def, String schema, String table, UUID target, byte[] enc) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into core.custom_field_value (tenant_id, id, custom_field_def_id, target_schema, target_table,
                       target_id, value_enc) values (?, ?, ?, ?, ?, ?, ?)""", tenant, id, def, schema, table, target,
                enc);
        return id;
    }

    @Override
    protected Seeded seed(UUID tenant) {
        UUID def = definition(tenant, "hr", TestCustomFieldTargets.TABLE, "secret_ref");
        UUID person = Ids.newId();
        String clear = "REF-" + person.toString().substring(0, 8);
        try {
            byte[] enc = asExport(tenant, () -> cipher.sealForSubject(tenant,
                    new EnvelopeCipher.Subject(SubjectKeys.PERSON, person),
                    "core.custom_field_value:" + def + ":" + person, clear));
            return new Seeded(value(tenant, def, "hr", TestCustomFieldTargets.TABLE, person, enc),
                    Map.of("value_enc", clear));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void organisationValuesOpenWithTheTenantKeyAndShreddedPersonsGiveNull() throws Exception {
        UUID tenant = tenant("tec-cf");
        // an organisation record: per-value key under the tenant KEK
        UUID unit = Ids.newId();
        UUID orgDef = definition(tenant, "core", "org_unit", "org_secret");
        byte[] orgEnc = asExport(tenant, () -> cipher.seal(tenant, "core.custom_field_value:" + orgDef + ":" + unit,
                "ORG-77"));
        UUID orgValue = value(tenant, orgDef, "core", "org_unit", unit, orgEnc);
        // a person whose key is destroyed afterwards (erasure)
        Seeded erased = seed(tenant);
        UUID person = ADMIN.queryForObject("select target_id from core.custom_field_value where id = ?", UUID.class,
                erased.rowId());
        subjectKeys.destroy(tenant, SubjectKeys.PERSON, person);
        Seeded kept = seed(tenant);

        Map<UUID, Map<String, Object>> got = asExport(tenant, () -> contributor().values(tenant,
                List.of(orgValue, erased.rowId(), kept.rowId())));
        assertThat(got).containsOnlyKeys(orgValue, erased.rowId(), kept.rowId());
        assertThat(got.get(orgValue)).containsEntry("value_enc", "ORG-77");
        assertThat(got.get(erased.rowId())).containsEntry("value_enc", null);
        assertThat(got.get(kept.rowId())).containsAllEntriesOf(kept.clearValues());
    }
}
