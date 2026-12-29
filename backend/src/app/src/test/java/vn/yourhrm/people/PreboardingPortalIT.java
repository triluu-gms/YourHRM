package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Pre-hire portal of direct hires (BR-PPL-061): HR issues a signed link, the new hire fills in the items without an
 * account (tenant from the link only), submits, HR rejects / verifies / waives, completion copies the contacts; hires
 * from Recruitment are refused (Recruitment's own pre-boarding).
 */
class PreboardingPortalIT extends SeparationTestBase {

    private ResultActions portal(String path, String json) throws Exception {
        return mvc.perform(post("/api/v1/people/preboarding-portal" + path)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private static String token(ResultActions r) throws Exception {
        return JsonPath.read(body(r), "$.session");
    }

    @Test
    void aDirectHireFillsInThePortalAndHrVerifiesIt() throws Exception {
        World w = world("preb-flow");
        UUID emp = w.emp().employmentId();

        String issued = body(postJson(w.hr(), "/api/v1/people/employments/" + emp + "/preboarding/link", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.invitation.status").value("OPEN"))
                .andExpect(jsonPath("$.invitation.items.length()").value(11)));
        String link = JsonPath.read(issued, "$.token");
        assertThat((String) JsonPath.read(issued, "$.portalPath")).startsWith("/preboarding#");
        assertThat(events(w.tenant(), "people.PreboardingStatusChanged")).hasSize(1);

        // tampered link refused; the real one opens a session
        portal("/session", "{\"token\":\"" + link + "x\"}").andExpect(status().isUnauthorized());
        String s = token(portal("/session", "{\"token\":\"" + link + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeName").isNotEmpty())
                .andExpect(jsonPath("$.items[0].code").value("MOBILE")));

        // incomplete submit and invalid values are refused
        portal("/submit", "{\"token\":\"" + s + "\"}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("preboarding-incomplete"));
        portal("/items/MOBILE", "{\"token\":\"" + s + "\",\"value\":\"abc\"}").andExpect(status().isBadRequest());

        s = token(portal("/items/MOBILE", "{\"token\":\"" + s + "\",\"value\":\"0912 345 678\"}")
                .andExpect(status().isOk()));
        s = token(portal("/items/PERSONAL_EMAIL", "{\"token\":\"" + s + "\",\"value\":\"An.Nguyen@Mail.vn\"}"));
        s = token(portal("/items/CURRENT_ADDRESS", "{\"token\":\"" + s + "\",\"value\":\"12 Lê Lợi, Huế\"}"));
        s = token(portal("/items/SI_NUMBER", "{\"token\":\"" + s + "\",\"value\":\"0123456789\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[4].value").doesNotExist())
                .andExpect(jsonPath("$.items[4].valueLast4").value("6789")));
        s = token(portal("/items/PRIVACY_CONSENT", "{\"token\":\"" + s + "\",\"consent\":true}"));
        String photo = body(mvc.perform(multipart("/api/v1/people/preboarding-portal/items/PHOTO/document")
                .file(new MockMultipartFile("file", "anh.png", "image/png", png()))
                .param("token", s)).andExpect(status().isOk()));
        s = JsonPath.read(photo, "$.session");
        Map<String, Object> sealed = ADMIN.queryForMap("""
                select i.value_enc, i.value_text from hr.preboarding_item i
                 where i.employment_id = ? and i.item_code = 'SI_NUMBER'""", emp);
        assertThat(sealed.get("value_text")).isNull();
        assertThat(new String((byte[]) sealed.get("value_enc"))).doesNotContain("0123456789");

        // HR waives the documents the new hire will bring on day one; then the submit goes through
        for (String code : List.of("ID_SCAN", "HEALTH_CERT")) {
            postJson(w.hr(), "/api/v1/people/preboarding-items/" + item(emp, code) + "/waive",
                    "{\"version\":0,\"reason\":\"nộp bản giấy ngày đầu\"}").andExpect(status().isOk());
        }
        portal("/items/ID_SCAN", "{\"token\":\"" + s + "\",\"value\":\"x\"}").andExpect(status().isConflict());
        s = token(portal("/submit", "{\"token\":\"" + s + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUBMITTED")));

        // a rejection goes back to the new hire with the reason
        postJson(w.hr(), "/api/v1/people/preboarding-items/" + item(emp, "MOBILE") + "/reject",
                "{\"version\":1,\"reason\":\"Số không liên lạc được\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OPEN"));
        s = token(portal("/session", "{\"token\":\"" + s + "\"}")
                .andExpect(jsonPath("$.items[0].status").value("REJECTED"))
                .andExpect(jsonPath("$.items[0].rejectionReason").value("Số không liên lạc được")));
        s = token(portal("/items/MOBILE", "{\"token\":\"" + s + "\",\"value\":\"0987654321\"}"));
        s = token(portal("/submit", "{\"token\":\"" + s + "\"}").andExpect(status().isOk()));

        // HR sees the SI number in full, verifies every submitted item: complete
        mvc.perform(get("/api/v1/people/preboarding-items/" + item(emp, "SI_NUMBER") + "/value").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.value").value("0123456789"));
        for (String code : List.of("MOBILE", "PERSONAL_EMAIL", "CURRENT_ADDRESS", "SI_NUMBER", "PRIVACY_CONSENT",
                "PHOTO")) {
            postJson(w.hr(), "/api/v1/people/preboarding-items/" + item(emp, code) + "/verify",
                    "{\"version\":" + itemVersion(emp, code) + "}").andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/people/employments/" + emp + "/preboarding").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.settledMandatoryItems").value(7));
        assertThat(ADMIN.queryForList("""
                        select c.contact_type || ':' || c.contact_value from hr.person_contact c
                          join hr.employment e on e.person_id = c.person_id where e.id = ? order by 1""",
                String.class, emp)).contains("MOBILE:0987654321", "PERSONAL_EMAIL:an.nguyen@mail.vn");
        assertThat(events(w.tenant(), "people.PreboardingStatusChanged"))
                .extracting(e -> JsonPath.read((String) e.get("payload"), "$.status"))
                .containsExactly("OPENED", "SUBMITTED", "SUBMITTED", "COMPLETED");
        portal("/session", "{\"token\":\"" + s + "\"}").andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/people/preboarding").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("COMPLETED"));
    }

    @Test
    void hiresFromRecruitmentUseRecruitmentsPortalAndLinksExpire() throws Exception {
        World w = world("preb-rec");
        UUID emp = w.emp().employmentId();
        String link = JsonPath.read(body(postJson(w.hr(), "/api/v1/people/employments/" + emp
                + "/preboarding/link", "{}").andExpect(status().isOk())), "$.token");
        ADMIN.update("update hr.preboarding_invitation set expires_at = now() - interval '1 minute' "
                + "where employment_id = ?", emp);
        portal("/session", "{\"token\":\"" + link + "\"}").andExpect(status().isUnauthorized());
        in(w.hr(), () -> preboarding.expire(java.time.LocalDate.now()));
        assertThat(ADMIN.queryForObject("select status from hr.preboarding_invitation where employment_id = ?",
                String.class, emp)).isEqualTo("EXPIRED");

        ADMIN.update("update hr.employment set rec_hire_id = ? where id = ?", UUID.randomUUID(), emp);
        postJson(w.hr(), "/api/v1/people/employments/" + emp + "/preboarding/link", "{}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("preboarding-by-recruitment"));
    }

    @org.springframework.beans.factory.annotation.Autowired
    vn.yourhrm.people.internal.application.preboarding.PreHireService preboarding;

    private static UUID item(UUID emp, String code) {
        return ADMIN.queryForObject("""
                select i.id from hr.preboarding_item i join hr.preboarding_invitation v on v.id = i.invitation_id
                 where i.employment_id = ? and i.item_code = ? order by v.created_at desc limit 1""",
                UUID.class, emp, code);
    }

    private static int itemVersion(UUID emp, String code) {
        return ADMIN.queryForObject("select version from hr.preboarding_item where id = ?", Integer.class,
                item(emp, code));
    }

    private static byte[] png() {
        return new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 0x0d, 'I', 'H', 'D', 'R', 0, 0,
            0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, 0x1f, 0x15, (byte) 0xc4, (byte) 0x89};
    }
}
