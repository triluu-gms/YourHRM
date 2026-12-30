package vn.yourhrm.recruitment.internal.hire;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.candidate.CandidateCipher;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * {@code rec.preboarding_item.value_enc} in the full tenant export (BR-SAAS-018, P2C): the structured value (JSON) of
 * the item, decrypted with the candidate subject DEK; nothing when the key was shredded.
 */
@Component
class PreboardingExport implements TenantExportContributor {

    private final RecDb db;
    private final CandidateCipher cipher;

    PreboardingExport(RecDb db, CandidateCipher cipher) {
        this.db = db;
        this.cipher = cipher;
    }

    @Override
    public String table() {
        return "rec.preboarding_item";
    }

    @Override
    public Set<String> columns() {
        return Set.of("value_enc");
    }

    @Override
    @RecTransactional(readOnly = true)
    public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
        Map<UUID, Map<String, Object>> out = new LinkedHashMap<>();
        if (rowIds.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select i.id, i.item_type_code, a.candidate_id, i.value_enc
                          from rec.preboarding_item i
                          join rec.application a on a.tenant_id = i.tenant_id and a.id = i.application_id
                         where i.tenant_id = :t and i.id in (:ids) and i.value_enc is not null""")
                .param("t", tenantId).param("ids", rowIds)
                .query(rs -> {
                    byte[] sealed = rs.getBytes("value_enc");
                    int keyVersion = ByteBuffer.wrap(sealed).getInt();
                    Map<String, Object> m = new LinkedHashMap<>();
                    try {
                        m.put("value_enc", cipher.decrypt(tenantId, rs.getObject("candidate_id", UUID.class),
                                PreboardingService.column(rs.getString("item_type_code")),
                                Arrays.copyOfRange(sealed, 4, sealed.length), keyVersion));
                    } catch (ApiException shredded) {
                        // anonymised meanwhile: no value
                    }
                    out.put(rs.getObject("id", UUID.class), m);
                });
        return out;
    }
}
