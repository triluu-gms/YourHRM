package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;

/**
 * Candidate portal security (D-rec-dev4-02): the signing key comes from the keyring per tenant, tokens carry its
 * version, rotation keeps the previous version for a grace period (an emergency rotation does not), every access is
 * audited without personal data, and links die when the application closes.
 */
class PortalSecurityIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);

    HiringFixtures.World world(String slug) {
        return rec.world(slug, RecruitmentPermissions.PREBOARDING_VIEW, RecruitmentPermissions.PREBOARDING_VERIFY,
                RecruitmentPermissions.PORTAL_KEY_MANAGE);
    }

    @Test
    void theSigningKeyComesFromTheKeyringCarriesItsVersionAndRotates() throws Exception {
        HiringFixtures.World w = world("rec-pk-rot");
        HiringFixtures.Hiring h = openChecklist(w, "Nguyễn Thị An");

        String l1 = link(w, h);
        assertThat(l1.split("\\.")).hasSize(5);
        assertThat(l1.split("\\.")[3]).isEqualTo("1");
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.portal_signing_key where tenant_id = ? and status = 'ACTIVE'
                   and key_version = 1 and length(wrapped_key) = 32""", Long.class, w.tenant())).isEqualTo(1L);
        session(l1).andExpect(status().isOk());

        // a manual rotation: the previous version still verifies, new sessions move to the new key
        rotate(w, "MANUAL").andExpect(status().isOk()).andExpect(jsonPath("$.activeVersion").value(2))
                .andExpect(jsonPath("$.previousVersion").value(1))
                .andExpect(jsonPath("$.previousVerifyUntil").isNotEmpty());
        String s = JsonPath.read(body(session(l1).andExpect(status().isOk())), "$.session");
        assertThat(s.split("\\.")[4]).isEqualTo("2");
        String l2 = link(w, h);
        assertThat(l2.split("\\.")[3]).isEqualTo("2");

        // only the version retired last is in grace
        rotate(w, null).andExpect(status().isOk()).andExpect(jsonPath("$.activeVersion").value(3));
        session(l1).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("portal-link-invalid"));
        session(l2).andExpect(status().isOk());
        String s3 = JsonPath.read(body(session(l2)), "$.session");

        // an emergency rotation refuses everything signed before it at once
        rotate(w, "COMPROMISED").andExpect(status().isOk()).andExpect(jsonPath("$.activeVersion").value(4));
        session(l2).andExpect(status().isUnauthorized());
        session(s3).andExpect(status().isUnauthorized());
        String l4 = link(w, h);
        assertThat(l4.split("\\.")[3]).isEqualTo("4");
        session(l4).andExpect(status().isOk());

        // a key older than the maximum age is rotated when the next link is issued
        ADMIN.update("""
                update rec.portal_signing_key set activated_at = now() - interval '91 days'
                 where tenant_id = ? and status = 'ACTIVE'""", w.tenant());
        assertThat(link(w, h).split("\\.")[3]).isEqualTo("5");
        assertThat(ADMIN.queryForObject("""
                select rotation_reason from rec.portal_signing_key where tenant_id = ? and key_version = 4""",
                String.class, w.tenant())).isEqualTo("SCHEDULED");
        session(l4).andExpect(status().isOk());

        String versions = body(mvc.perform(get(BASE + "/portal-keys").with(as(w.hr()))).andExpect(status().isOk()));
        assertThat(JsonPath.<List<Integer>>read(versions, "$[*].version")).containsExactly(5, 4, 3, 2, 1);
        assertThat(versions).doesNotContain("wrapped").doesNotContain("\"key\"");
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'ROTATE_PORTAL_KEY'""",
                Long.class, w.tenant())).isEqualTo(3L);

        rotate(w, "WHATEVER").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-rotation-reason"));
    }

    @Test
    void aTenantsKeyDoesNotSignAnotherTenantsLinks() throws Exception {
        HiringFixtures.World a = world("rec-pk-ta");
        HiringFixtures.World b = world("rec-pk-tb");
        String la = link(a, openChecklist(a, "Trần Văn Bình"));
        link(b, openChecklist(b, "Lê Thị Cúc"));
        String forged = b.tenant() + la.substring(la.indexOf('.'));
        session(forged).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("portal-link-invalid"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'PORTAL_ACCESS'""",
                Long.class, b.tenant())).as("a forged token is never written to the named tenant's audit")
                .isEqualTo(0L);
    }

    @Test
    void rotatingNeedsThePermission() throws Exception {
        HiringFixtures.World w = rec.world("rec-pk-perm", RecruitmentPermissions.PREBOARDING_VIEW);
        mvc.perform(post(BASE + "/portal-keys/rotate").with(as(w.hr()))).andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/portal-keys").with(as(w.hr()))).andExpect(status().isForbidden());
    }

    @Test
    void everyPortalAccessIsAuditedWithoutPersonalData() throws Exception {
        HiringFixtures.World w = world("rec-pk-audit");
        HiringFixtures.Hiring h = openChecklist(w, "Phạm Văn Dũng");
        String l = link(w, h);
        UUID linkId = UUID.fromString(l.split("\\.")[1]);
        String s = JsonPath.read(body(session(l).andExpect(status().isOk())), "$.session");
        portal("/preboarding/items/CCCD", "{\"token\":\"" + s + "\",\"value\":\"001095012345\"}")
                .andExpect(status().isOk());
        ADMIN.update("update rec.candidate_portal_token set revoked_at = now() where tenant_id = ? and id = ?",
                w.tenant(), linkId);
        session(l).andExpect(status().isUnauthorized());

        List<String> outcomes = ADMIN.queryForList("""
                select change->>'operation' || ':' || (change->>'outcome') from audit.audit_event
                 where tenant_id = ? and action = 'PORTAL_ACCESS' and object_type = 'candidate_portal_link'
                   and object_id = ? order by occurred_at, id""", String.class, w.tenant(), linkId);
        assertThat(outcomes).containsExactly("OPEN:GRANTED", "SUBMIT_ITEM:GRANTED", "OPEN:DENIED_REVOKED");
        List<String> changes = ADMIN.queryForList("""
                select change::text from audit.audit_event where tenant_id = ? and action = 'PORTAL_ACCESS'""",
                String.class, w.tenant());
        assertThat(changes).allSatisfy(c -> assertThat(c).contains(h.application().toString())
                .doesNotContain("001095012345").doesNotContain("Phạm").doesNotContain(l).doesNotContain(s));
    }

    @ParameterizedTest
    @ValueSource(strings = {"REJECTED", "WITHDRAWN", "CLOSED", "HIRED"})
    void linksAreRevokedWhenTheApplicationCloses(String closed) throws Exception {
        HiringFixtures.World w = world("rec-pk-close-" + closed.toLowerCase());
        HiringFixtures.Hiring h = openChecklist(w, "Võ Thị Em");
        String l = link(w, h);
        String s = JsonPath.read(body(session(l).andExpect(status().isOk())), "$.session");

        ADMIN.update("""
                update rec.application
                   set status = ?, rejection_reason_code = case when ? = 'REJECTED' then 'NOT_FIT' end,
                       decided_by = case when ? = 'REJECTED' then cast(? as uuid) end,
                       withdrawal_reason_code = case when ? = 'WITHDRAWN' then 'OTHER_OFFER' end,
                       hired_at = case when ? = 'HIRED' then now() end, closed_at = now()
                 where tenant_id = ? and id = ?""",
                closed, closed, closed, UUID.randomUUID().toString(), closed, closed, w.tenant(), h.application());

        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.candidate_portal_token where tenant_id = ? and application_id = ?
                   and revoked_at is null""", Long.class, w.tenant(), h.application())).isZero();
        session(l).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("portal-link-invalid"));
        session(s).andExpect(status().isUnauthorized());

        // even a link the trigger missed (revocation undone by hand) is refused while the application is closed
        ADMIN.update("update rec.candidate_portal_token set revoked_at = null where tenant_id = ? and application_id = ?",
                w.tenant(), h.application());
        session(l).andExpect(status().isUnauthorized());
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'PORTAL_ACCESS'
                   and change->>'outcome' = 'DENIED_APPLICATION_CLOSED'""", Long.class, w.tenant())).isEqualTo(1L);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    HiringFixtures.Hiring openChecklist(HiringFixtures.World w, String name) throws Exception {
        HiringFixtures.Hiring h = rec.accepted(w, name);
        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isOk());
        return h;
    }

    String link(HiringFixtures.World w, HiringFixtures.Hiring h) throws Exception {
        return JsonPath.read(body(mvc.perform(post(BASE + "/applications/" + h.application()
                + "/preboarding/portal-link").with(as(w.hr()))).andExpect(status().isOk())), "$.link");
    }

    ResultActions rotate(HiringFixtures.World w, String reason) throws Exception {
        var req = post(BASE + "/portal-keys/rotate").with(as(w.hr()));
        if (reason != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"" + reason + "\"}");
        }
        return mvc.perform(req);
    }

    ResultActions session(String token) throws Exception {
        return portal("/session", "{\"token\":\"" + token + "\"}");
    }

    ResultActions portal(String path, String json) throws Exception {
        return mvc.perform(post(BASE + "/portal" + path).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }
}
