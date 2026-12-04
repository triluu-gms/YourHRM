package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.PayslipWorld.World;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * E-mailing payslips (US-PAY-096, BR-PAY-102/103): with a password set, the PDF is attached protected by it (AES-256);
 * without, the e-mail is a notice with the ESS link; every attempt is tracked and audited; C&B can resend; the tenant
 * can switch to link-only.
 */
class PayslipEmailIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final String BASE = "/api/v1/payroll/payslips";
    static final String SECRET = "Sóng-biển#2027";

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    Documents documents;

    static Map<String, Object> delivery(UUID payslip, int attempt) {
        return ADMIN.queryForMap("""
                select channel, status, attachment_document_id, attachment_sha256, password_set_at_used is not null as pwd,
                       notification_id
                  from pay.payslip_delivery where payslip_id = ? order by created_at, attempt_no offset ? limit 1""",
                payslip, attempt - 1);
    }

    @Test
    void protectedAttachmentWithAPasswordNoticeWithoutResendAndLinkOnly() throws Exception {
        World w = PayslipWorld.world(mvc, events, ADMIN, FIX, "pay-slip-email", 2);
        TestUser a = PPL.userWith(w.tenant(), "SELF", List.of(), PayrollPermissions.PAYSLIP_SELF,
                PayrollPermissions.PAYSLIP_VIEW);
        PPL.link(a, new PeopleFixtures.Employee(w.person(), w.employment(), null));
        TestUser b = PPL.userWith(w.tenant(), "SELF", List.of(), PayrollPermissions.PAYSLIP_SELF,
                PayrollPermissions.PAYSLIP_VIEW);
        PPL.link(b, new PeopleFixtures.Employee(w.persons().get(1), w.employments().get(1), null));
        ADMIN.update("update core.user_account set email = login where id in (?, ?)", a.userId(), b.userId());
        mvc.perform(put(BASE + "/ess/password").with(PayslipPasswordIT.stepUp(a))
                .contentType(MediaType.APPLICATION_JSON).content(PayslipPasswordIT.body(w.employment(), SECRET)))
                .andExpect(status().isOk());

        UUID run = PayslipWorld.approvedRun(mvc, ADMIN, w);
        PayslipWorld.template(mvc, w.pay(), "PAY_PAYSLIP");
        UUID slipA = PayslipPublishIT.slip(run, w.employment());
        UUID slipB = PayslipPublishIT.slip(run, w.employments().get(1));
        mvc.perform(post(BASE + "/publish-due").param("at", "2027-02-05T01:00:00Z").with(as(w.pay())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.published").value(2))
                .andExpect(jsonPath("$.needsPrint").value(0)).andExpect(jsonPath("$.failures").value(0));

        // A: the PDF attached, protected with A's own password
        Map<String, Object> da = delivery(slipA, 1);
        assertThat(da).containsEntry("channel", "EMAIL_PDF").containsEntry("status", "QUEUED")
                .containsEntry("pwd", true);
        UUID attachment = (UUID) da.get("attachment_document_id");
        assertThat(ADMIN.queryForObject("""
                select document_type_code || ':' || confidentiality || ':' || status from core.document where id = ?""",
                String.class, attachment)).isEqualTo("PAY_PAYSLIP_EMAIL:RESTRICTED:ACTIVE");
        byte[] bytes = SimulationIT.in(w.pay(), () -> documents.content(attachment, 1));
        String raw = new String(bytes, StandardCharsets.ISO_8859_1);
        assertThat(raw).contains("/Encrypt").contains("/AESV3");
        assertThat(PayslipWorld.sha256(bytes)).isEqualTo(da.get("attachment_sha256"));
        assertThat(ADMIN.queryForObject("""
                select n.event_code || ':' || d.has_attachment from core.notification n
                  join core.notification_delivery d on d.tenant_id = n.tenant_id and d.notification_id = n.id
                 where n.id = ? and d.channel = 'EMAIL'""", String.class, da.get("notification_id")))
                .isEqualTo("pay.PayslipEmailed:true");

        // B: no password, a notice with the ESS link
        Map<String, Object> db = delivery(slipB, 1);
        assertThat(db).containsEntry("channel", "EMAIL_LINK").containsEntry("status", "QUEUED");
        assertThat(db.get("attachment_document_id")).isNull();
        assertThat(ADMIN.queryForObject("""
                select n.event_code || ':' || d.has_attachment || ':' || n.deep_link from core.notification n
                  join core.notification_delivery d on d.tenant_id = n.tenant_id and d.notification_id = n.id
                 where n.id = ? and d.channel = 'EMAIL'""", String.class, db.get("notification_id")))
                .isEqualTo("pay.PayslipPublished:false:/ess/payroll/payslips/" + slipB);

        // tracked: C&B sees the attempts; another legal entity's C&B does not
        mvc.perform(get(BASE + "/" + slipA + "/deliveries").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].channel").value("EMAIL_PDF"))
                .andExpect(jsonPath("$[0].status").value("QUEUED"));
        mvc.perform(get(BASE + "/" + slipA + "/deliveries").with(as(w.otherLe()))).andExpect(status().isNotFound());
        mvc.perform(post(BASE + "/" + slipA + "/resend").with(as(w.otherLe()))).andExpect(status().isNotFound());

        // resend: a new attempt, audited
        mvc.perform(post(BASE + "/" + slipA + "/resend").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.channel").value("EMAIL_PDF")).andExpect(jsonPath("$.attemptNo").value(2));
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = 'pay.PayslipEmailed'""", Integer.class, w.tenant(), a.userId())).isEqualTo(2);

        // link-only tenant: no attachment any more
        ADMIN.update("insert into core.setting_value (tenant_id, setting_key, value) values (?, ?, 'false')",
                w.tenant(), "pay.payslip_email_attachment");
        mvc.perform(post(BASE + "/" + slipA + "/resend").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.channel").value("EMAIL_LINK")).andExpect(jsonPath("$.attemptNo").value(1));

        assertThat(ADMIN.queryForList("""
                select action from audit.audit_event where tenant_id = ? and object_type = 'payslip_delivery'
                   and action like 'PAYSLIP_%' order by occurred_at""", String.class, w.tenant()))
                .containsExactly("PAYSLIP_SEND", "PAYSLIP_SEND", "PAYSLIP_RESEND", "PAYSLIP_RESEND");
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'NOTIFICATION_ATTACHMENT_SENT'""",
                Integer.class, w.tenant())).isEqualTo(2);
        // the password never leaves the encrypted column
        assertThat(ADMIN.queryForList("select coalesce(change::text, '') from audit.audit_event where tenant_id = ?",
                String.class, w.tenant())).noneMatch(s -> s.contains(SECRET));
    }
}
