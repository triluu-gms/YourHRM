package vn.yourhrm.recruitment.internal.privacy;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.candidate.CandidateCipher;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Recruitment's part of the full tenant export at offboarding (BR-SAAS-018, P2C): the clear values of the candidate
 * columns the platform cannot read. The P3 ciphertext ({@code *_enc}, candidate subject DEK) is decrypted with the
 * module's own keys. The blind indexes ({@code *_bidx}) are not exported (SAAS-P2C-01, excluded by the platform) and
 * the portal secrets are declared excluded ({@link Secrets}, SAAS-P2C-02). A candidate whose key was shredded
 * (anonymised, NFR-REC-009) has no values. The pre-boarding values are {@code PreboardingExport} in the hire package
 * (they share its value format).
 */
final class RecTenantExport {

    private RecTenantExport() {
    }

    /** Decrypts, or null when the key was shredded (the record was anonymised meanwhile). */
    static String open(CandidateCipher cipher, UUID tenant, UUID candidate, String column, byte[] sealed,
            int keyVersion) {
        try {
            return cipher.decrypt(tenant, candidate, column, sealed, keyVersion);
        } catch (ApiException shredded) {
            return null;
        }
    }

    /** {@code rec.candidate}: e-mail, phone, address, identity document number (not their blind indexes). */
    @Component
    static class Candidates implements TenantExportContributor {

        private static final List<String> ENC = List.of("email", "phone", "address", "id_doc");

        private final RecDb db;
        private final CandidateCipher cipher;

        Candidates(RecDb db, CandidateCipher cipher) {
            this.db = db;
            this.cipher = cipher;
        }

        @Override
        public String table() {
            return "rec.candidate";
        }

        @Override
        public Set<String> columns() {
            return Set.of("email_enc", "phone_enc", "address_enc", "id_doc_enc");
        }

        @Override
        @RecTransactional(readOnly = true)
        public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
            Map<UUID, Map<String, Object>> out = new LinkedHashMap<>();
            if (rowIds.isEmpty()) {
                return out;
            }
            db.jdbc().sql("""
                            select id, subject_key_version, email_enc, phone_enc, address_enc, id_doc_enc
                              from rec.candidate where tenant_id = :t and id in (:ids)""")
                    .param("t", tenantId).param("ids", rowIds)
                    .query(rs -> {
                        UUID id = rs.getObject("id", UUID.class);
                        int kv = rs.getInt("subject_key_version");
                        Map<String, Object> m = new LinkedHashMap<>();
                        for (String c : ENC) {
                            byte[] sealed = rs.getBytes(c + "_enc");
                            if (sealed != null) {
                                String plain = open(cipher, tenantId, id, c, sealed, kv);
                                if (plain != null) {
                                    m.put(c + "_enc", plain);
                                }
                            }
                        }
                        out.put(id, m);
                    });
            return out;
        }
    }

    /**
     * Portal secrets never exported, whatever their type (SAAS-P2C-02): the SHA-256 of a candidate portal link secret
     * and the wrapped signing keys of the portal.
     */
    @Component
    static class Secrets implements TenantExportExclusions {

        @Override
        public Map<String, TenantExportExclusion> excludedColumns() {
            return Map.of(
                    "rec.candidate_portal_token.secret_sha256", TenantExportExclusion.SECURITY_SECRET,
                    "rec.portal_signing_key.wrapped_key", TenantExportExclusion.SECURITY_SECRET);
        }
    }

    /** {@code rec.candidate_file.parsed_enc}: the CV parse proposal (JSON). */
    @Component
    static class CandidateFiles implements TenantExportContributor {

        private final RecDb db;
        private final CandidateCipher cipher;

        CandidateFiles(RecDb db, CandidateCipher cipher) {
            this.db = db;
            this.cipher = cipher;
        }

        @Override
        public String table() {
            return "rec.candidate_file";
        }

        @Override
        public Set<String> columns() {
            return Set.of("parsed_enc");
        }

        @Override
        @RecTransactional(readOnly = true)
        public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
            Map<UUID, Map<String, Object>> out = new LinkedHashMap<>();
            if (rowIds.isEmpty()) {
                return out;
            }
            db.jdbc().sql("""
                            select f.id, f.candidate_id, c.subject_key_version, f.parsed_enc
                              from rec.candidate_file f
                              join rec.candidate c on c.tenant_id = f.tenant_id and c.id = f.candidate_id
                             where f.tenant_id = :t and f.id in (:ids) and f.parsed_enc is not null""")
                    .param("t", tenantId).param("ids", rowIds)
                    .query(rs -> {
                        UUID id = rs.getObject("id", UUID.class);
                        String plain = open(cipher, tenantId, rs.getObject("candidate_id", UUID.class), "parsed",
                                rs.getBytes("parsed_enc"), rs.getInt("subject_key_version"));
                        Map<String, Object> m = new LinkedHashMap<>();
                        if (plain != null) {
                            m.put("parsed_enc", plain);
                        }
                        out.put(id, m);
                    });
            return out;
        }
    }
}
