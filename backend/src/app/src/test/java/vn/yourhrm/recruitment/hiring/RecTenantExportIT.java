package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.candidate.CandidateCipher;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;

/**
 * BR-SAAS-018 (P2C): Recruitment supplies the clear values of its P3 / encrypted columns to the full tenant export:
 * candidate contacts, pre-boarding values; nothing for another tenant, nothing once shredded. SAAS-P2C-01/02: the
 * blind indexes are not exported and the portal secrets (link secret hash, wrapped signing key) are declared excluded
 * and never come out of {@code saas.export_tenant_rows}.
 */
class RecTenantExportIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);

    @Autowired
    List<TenantExportContributor> contributors;
    @Autowired
    CandidateCipher cipher;

    TenantExportContributor of(String table) {
        return contributors.stream().filter(c -> c.table().equals(table)).findFirst().orElseThrow();
    }

    @Test
    void candidateAndPreboardingValuesInClear() throws Exception {
        HiringFixtures.World w = rec.world("rec-export", RecruitmentPermissions.PREBOARDING_VIEW,
                RecruitmentPermissions.PREBOARDING_VERIFY, RecruitmentPermissions.PRIVACY_UPDATE);
        HiringFixtures.Hiring h = rec.accepted(w, "Lê Văn Xuất");
        UUID c = h.candidate();
        CandidateCipher.Sealed s = in(w.tenant(), () -> cipher.encrypt(w.tenant(), c, "email", "xuat.le@example.vn"));
        ADMIN.update("""
                update rec.candidate set email_enc = ?, email_bidx = ?, subject_key_version = ?
                 where tenant_id = ? and id = ?""", s.ciphertext(), new byte[] {(byte) 0xab, 1}, s.keyVersion(),
                w.tenant(), c);
        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isOk());
        mvc.perform(put(BASE + "/applications/" + h.application() + "/preboarding/items/TAX_CODE").with(as(w.hr()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"8123456789\"}"))
                .andExpect(status().isOk());
        UUID item = ADMIN.queryForObject("""
                select id from rec.preboarding_item where tenant_id = ? and application_id = ?
                   and item_type_code = 'TAX_CODE'""", UUID.class, w.tenant(), h.application());

        TenantExportContributor candidates = of("rec.candidate");
        assertThat(candidates.columns()).containsExactlyInAnyOrder("email_enc", "phone_enc", "address_enc",
                "id_doc_enc");
        Map<UUID, Map<String, Object>> v = in(w.tenant(), () -> candidates.values(w.tenant(), List.of(c)));
        assertThat(v.get(c)).containsEntry("email_enc", "xuat.le@example.vn").doesNotContainKey("email_bidx")
                .doesNotContainKey("phone_enc");
        Map<UUID, Map<String, Object>> p = in(w.tenant(),
                () -> of("rec.preboarding_item").values(w.tenant(), List.of(item)));
        assertThat(p.get(item).get("value_enc").toString()).contains("8123456789");
        assertThat(of("rec.candidate_file").columns()).containsExactly("parsed_enc");

        // another tenant's rows are never returned
        UUID other = FIX.tenant("rec-export-other");
        assertThat(in(other, () -> candidates.values(other, List.of(c)))).isEmpty();

        // after anonymisation (key shredded, columns nulled) nothing is left to export
        mvc.perform(post(BASE + "/candidates/" + c + "/anonymise").with(as(w.hr()))).andExpect(status().isOk());
        assertThat(in(w.tenant(), () -> candidates.values(w.tenant(), List.of(c))).get(c)).isEmpty();
        assertThat(in(w.tenant(), () -> of("rec.preboarding_item").values(w.tenant(), List.of(item)))).isEmpty();
    }

    @Test
    void portalSecretsAndBlindIndexesNeverReachTheTenantExport() throws Exception {
        HiringFixtures.World w = rec.world("rec-export-sec", RecruitmentPermissions.PREBOARDING_VIEW,
                RecruitmentPermissions.PREBOARDING_VERIFY);
        HiringFixtures.Hiring h = rec.accepted(w, "Trần Bí Mật");
        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isOk());
        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/portal-link").with(as(w.hr())))
                .andExpect(status().isOk());
        ADMIN.update("update rec.candidate set email_bidx = ? where tenant_id = ? and id = ?",
                new byte[] {(byte) 0xab, 1}, w.tenant(), h.candidate());

        Map<String, TenantExportExclusion> declared = new java.util.HashMap<>();
        exclusions.forEach(e -> declared.putAll(e.excludedColumns()));
        assertThat(declared).containsEntry("rec.candidate_portal_token.secret_sha256",
                TenantExportExclusion.SECURITY_SECRET).containsEntry("rec.portal_signing_key.wrapped_key",
                TenantExportExclusion.SECURITY_SECRET);

        for (String[] t : new String[][] {{"rec.candidate_portal_token", "secret_sha256"},
                {"rec.portal_signing_key", "wrapped_key"}, {"rec.candidate", "email_bidx"}}) {
            String[] excluded = declared.keySet().stream().filter(k -> k.startsWith(t[0] + "."))
                    .map(k -> k.substring(t[0].length() + 1)).toArray(String[]::new);
            for (boolean withList : new boolean[] {true, false}) {
                List<String> rows = withList
                        ? ADMIN.queryForList("select r::text from saas.export_tenant_rows(?, ?, null, 100, ?) r",
                                String.class, w.tenant(), t[0], excluded)
                        : ADMIN.queryForList("select r::text from saas.export_tenant_rows(?, ?, null, 100) r",
                                String.class, w.tenant(), t[0]);
                assertThat(rows).as(t[0]).isNotEmpty();
                assertThat(rows).as(t[0] + "." + t[1]).noneMatch(r -> r.contains("\"" + t[1] + "\""));
            }
        }
    }

    @Autowired
    List<TenantExportExclusions> exclusions;

    static <T> T in(UUID tenant, Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, null, "tenant-export", null), op);
    }
}
