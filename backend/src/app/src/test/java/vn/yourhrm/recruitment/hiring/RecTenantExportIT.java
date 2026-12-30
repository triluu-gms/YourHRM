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
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;

/**
 * BR-SAAS-018 (P2C): Recruitment supplies the clear values of its P3 / encrypted columns to the full tenant export:
 * candidate contacts and blind indexes, pre-boarding values; nothing for another tenant, nothing once shredded.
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
        assertThat(candidates.columns()).contains("email_enc", "phone_enc", "address_enc", "id_doc_enc",
                "email_bidx");
        Map<UUID, Map<String, Object>> v = in(w.tenant(), () -> candidates.values(w.tenant(), List.of(c)));
        assertThat(v.get(c)).containsEntry("email_enc", "xuat.le@example.vn").containsEntry("email_bidx", "ab01")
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

    static <T> T in(UUID tenant, Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, null, "tenant-export", null), op);
    }
}
