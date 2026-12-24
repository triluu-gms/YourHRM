package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Pre-boarding (BR-REC-048/049, C-02, C-13, NFR-REC-004/011): configurable checklist, values validated and encrypted
 * under the candidate subject key, the candidate portal by magic link, HR verification and Ready to hire.
 */
class PreboardingIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);

    HiringFixtures.World world(String slug) {
        return rec.world(slug, RecruitmentPermissions.PREBOARDING_VIEW, RecruitmentPermissions.PREBOARDING_VERIFY,
                RecruitmentPermissions.PREBOARDING_VIEW_SENSITIVE, RecruitmentPermissions.PREBOARDING_CONFIG);
    }

    @Test
    void checklistConfigurationRefusesDepositsAndGuardsTheJudicialRecord() throws Exception {
        HiringFixtures.World w = world("rec-pb-cfg");
        String types = body(mvc.perform(get(BASE + "/preboarding-item-types").with(as(w.hr())))
                .andExpect(status().isOk()));
        List<Boolean> judicial = JsonPath.read(types, "$[?(@.code == 'JUDICIAL_RECORD')].enabled");
        assertThat(judicial).containsExactly(false);

        putJson(w.hr(), "/preboarding-item-types/DEPOSIT_CASH", """
                {"nameVi":"Tiền đặt cọc","valueKind":"TEXT","handoffGroup":"PERSON"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("deposit-or-original-not-allowed"));
        putJson(w.hr(), "/preboarding-item-types/JUDICIAL_RECORD", """
                {"nameVi":"Phiếu lý lịch tư pháp","valueKind":"NONE","handoffGroup":"DOCUMENTS",
                 "requiresDocument":true,"enabled":true}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("judicial-record-needs-legal-basis"));
        putJson(w.hr(), "/preboarding-item-types/JUDICIAL_RECORD", """
                {"nameVi":"Phiếu lý lịch tư pháp","valueKind":"NONE","handoffGroup":"DOCUMENTS",
                 "requiresDocument":true,"enabled":true,"mandatory":false,
                 "legalBasisNote":"Vị trí thủ quỹ: Luật Lý lịch tư pháp"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.sensitive").value(true));
    }

    @Test
    void candidateFillsTheChecklistThroughThePortalAndHrMakesItReadyToHire() throws Exception {
        HiringFixtures.World w = world("rec-pb-flow");
        HiringFixtures.Hiring h = rec.accepted(w, "Nguyễn Thị An");

        // no accepted offer -> no checklist
        HiringFixtures.Hiring other = rec.accepted(w, "Trần Văn Bình");
        ADMIN.update("update rec.offer set status = 'WITHDRAWN' where tenant_id = ? and id = ?", w.tenant(),
                other.offer());
        mvc.perform(post(BASE + "/applications/" + other.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("offer-not-accepted"));

        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.preboardingStatus").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.items[?(@.itemTypeCode == 'JUDICIAL_RECORD')]").isEmpty())
                .andExpect(jsonPath("$.ready").value(false));

        // the candidate: magic link -> session -> values (validated)
        String link = JsonPath.read(body(mvc.perform(post(BASE + "/applications/" + h.application()
                + "/preboarding/portal-link").with(as(w.hr()))).andExpect(status().isOk())), "$.link");
        String session = JsonPath.read(body(portal("/session", "{\"token\":\"" + link + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.purpose").value("PREBOARDING"))), "$.session");
        portal("/session", "{\"token\":\"" + link.substring(0, link.length() - 3) + "abc\"}")
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("portal-link-invalid"));
        portal("/preboarding/items/CCCD", "{\"token\":\"" + session + "\",\"value\":\"12345\"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-cccd"));
        session = JsonPath.read(body(portal("/preboarding/items/CCCD",
                "{\"token\":\"" + session + "\",\"value\":\"001095012345\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.code == 'CCCD')].valueLast4").value("2345"))), "$.session");
        session = JsonPath.read(body(portal("/preboarding/items/TAX_CODE",
                "{\"token\":\"" + session + "\",\"value\":\"8123456789\"}").andExpect(status().isOk())), "$.session");
        portal("/preboarding/items/BANK_ACCOUNT", "{\"token\":\"" + session + "\",\"value\":\"0123456789\"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("bank-code-required"));
        session = JsonPath.read(body(portal("/preboarding/items/BANK_ACCOUNT", "{\"token\":\"" + session
                + "\",\"value\":\"0123456789\",\"details\":{\"bankCode\":\"VCB\",\"holderName\":\"NGUYEN THI AN\"}}")
                .andExpect(status().isOk())), "$.session");
        portal("/preboarding/items/PERMANENT_ADDRESS", "{\"token\":\"" + session
                + "\",\"value\":\"12 Lý Thường Kiệt, Hoàn Kiếm, Hà Nội\"}").andExpect(status().isOk());

        // P3 at rest: no plaintext in the row, the subject key decrypts it (audited reveal)
        byte[] stored = ADMIN.queryForObject("""
                select value_enc from rec.preboarding_item where tenant_id = ? and application_id = ?
                   and item_type_code = 'CCCD'""", byte[].class, w.tenant(), h.application());
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("001095012345");

        String checklist = body(mvc.perform(get(BASE + "/applications/" + h.application() + "/preboarding")
                .with(as(w.hr()))).andExpect(status().isOk()));
        UUID cccd = item(checklist, "CCCD");
        mvc.perform(get(BASE + "/preboarding-items/" + cccd + "/value").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.value.value").value("001095012345"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'VIEW_SENSITIVE'
                   and object_type = 'preboarding_item' and object_id = ?""", Long.class, w.tenant(), cccd))
                .isEqualTo(1L);

        // the CCCD needs its scan before it can be verified; HR attaches it
        mvc.perform(post(BASE + "/preboarding-items/" + cccd + "/verify").with(as(w.hr())))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("scan-required"));
        putJson(w.hr(), "/applications/" + h.application() + "/preboarding/items/CCCD",
                "{\"documentId\":\"" + UUID.randomUUID() + "\"}").andExpect(status().isOk());
        putJson(w.hr(), "/applications/" + h.application() + "/preboarding/items/HEALTH_CERT",
                "{\"documentId\":\"" + UUID.randomUUID() + "\"}").andExpect(status().isOk());

        for (String code : List.of("CCCD", "TAX_CODE", "BANK_ACCOUNT", "PERMANENT_ADDRESS")) {
            mvc.perform(post(BASE + "/preboarding-items/" + item(checklist, code) + "/verify").with(as(w.hr())))
                    .andExpect(status().isOk());
        }
        assertThat(rec.applicationStatus(w, h.application())).isEqualTo("OFFERED");
        String done = body(mvc.perform(post(BASE + "/preboarding-items/" + item(checklist, "HEALTH_CERT")
                + "/verify").with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.ready").value(true))
                .andExpect(jsonPath("$.preboardingStatus").value("READY")));
        assertThat(done).doesNotContain("001095012345");
        assertThat(rec.applicationStatus(w, h.application())).isEqualTo("READY_TO_HIRE");

        // a rejection takes the application back
        mvc.perform(post(BASE + "/preboarding-items/" + item(checklist, "TAX_CODE") + "/reject").with(as(w.hr()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Sai mã số thuế\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.preboardingStatus").value("IN_PROGRESS"));
        assertThat(rec.applicationStatus(w, h.application())).isEqualTo("OFFERED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.stage_history where tenant_id = ? and application_id = ?""", Long.class,
                w.tenant(), h.application())).isEqualTo(2L);
    }

    @Test
    void anotherTenantsUserCannotSeeTheChecklist() throws Exception {
        HiringFixtures.World w = world("rec-pb-iso");
        HiringFixtures.Hiring h = rec.accepted(w, "Lê Văn Cường");
        HiringFixtures.World other = world("rec-pb-iso2");
        mvc.perform(get(BASE + "/applications/" + h.application() + "/preboarding").with(as(other.hr())))
                .andExpect(status().isNotFound());
    }

    static UUID item(String checklist, String code) {
        List<String> ids = JsonPath.read(checklist, "$.items[?(@.itemTypeCode == '" + code + "')].id");
        return UUID.fromString(ids.getFirst());
    }

    ResultActions portal(String path, String json) throws Exception {
        return mvc.perform(post(BASE + "/portal" + path).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions putJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(put(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }
}
