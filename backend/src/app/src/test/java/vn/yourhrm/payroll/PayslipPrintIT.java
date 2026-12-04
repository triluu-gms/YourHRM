package vn.yourhrm.payroll;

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
 * Printed payslips (US-PAY-097, BR-PAY-103): the payslips of employees nobody can notify are marked at publication,
 * C&B can mark others; one unencrypted PDF per pay group is produced, each payslip stamped printed with a PRINT
 * delivery, the batch audited; scope by legal entity.
 */
class PayslipPrintIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final String BASE = "/api/v1/payroll/payslips";

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    Documents documents;

    @Test
    void oneUnencryptedPdfPerPayGroupForThePayslipsToPrint() throws Exception {
        World w = PayslipWorld.world(mvc, events, ADMIN, FIX, "pay-slip-print", 2);
        TestUser a = PPL.userWith(w.tenant(), "SELF", List.of(), PayrollPermissions.PAYSLIP_SELF);
        PPL.link(a, new PeopleFixtures.Employee(w.person(), w.employment(), null));
        TestUser printer = PPL.userWith(w.tenant(), "LEGAL_ENTITY", List.of(w.le()), PayrollPermissions.PAYSLIP_PRINT,
                PayrollPermissions.PAYSLIP_VIEW);
        TestUser otherPrinter = PPL.userWith(w.tenant(), "LEGAL_ENTITY", List.of(w.le2()),
                PayrollPermissions.PAYSLIP_PRINT, PayrollPermissions.PAYSLIP_VIEW);
        UUID run = PayslipWorld.approvedRun(mvc, ADMIN, w);
        PayslipWorld.template(mvc, w.pay(), "PAY_PAYSLIP");
        UUID slipA = PayslipPublishIT.slip(run, w.employment());
        UUID slipB = PayslipPublishIT.slip(run, w.employments().get(1));
        mvc.perform(post(BASE + "/publish-due").param("at", "2027-02-05T01:00:00Z").with(as(w.pay())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.needsPrint").value(1));

        // B has nobody to notify: on the print list; scope and permission
        mvc.perform(get(BASE + "/runs/" + run + "/print-list").with(as(printer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(slipB.toString()));
        mvc.perform(get(BASE + "/runs/" + run + "/print-list").with(as(otherPrinter)))
                .andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/runs/" + run + "/print-list").with(as(w.pay()))).andExpect(status().isForbidden());

        // C&B marks A too (e.g. no e-mail address)
        mvc.perform(put(BASE + "/" + slipA + "/needs-print").with(as(printer)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"needsPrint\":true}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.needsPrint").value(true));
        mvc.perform(put(BASE + "/" + slipA + "/needs-print").with(as(otherPrinter))
                .contentType(MediaType.APPLICATION_JSON).content("{\"needsPrint\":true}"))
                .andExpect(status().isNotFound());

        // the batch: one PDF for the pay group, unencrypted
        String res = mvc.perform(post(BASE + "/runs/" + run + "/print-batches").with(as(printer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].payslipCount").value(2)).andExpect(jsonPath("$[0].batchNo").value(1))
                .andExpect(jsonPath("$[0].payGroupId").value(w.group().toString()))
                .andReturn().getResponse().getContentAsString();
        UUID batch = UUID.fromString(JsonPath.read(res, "$[0].id"));
        UUID doc = UUID.fromString(JsonPath.read(res, "$[0].documentId"));
        assertThat(ADMIN.queryForObject("""
                select document_type_code || ':' || owner_entity_type || ':' || status from core.document where id = ?""",
                String.class, doc)).isEqualTo("PAY_PAYSLIP_PRINT:pay.payslip_print_batch:ACTIVE");
        byte[] bytes = SimulationIT.in(printer, () -> documents.content(doc, 1));
        String raw = new String(bytes, StandardCharsets.ISO_8859_1);
        assertThat(raw).startsWith("%PDF").doesNotContain("/Encrypt");
        assertThat(PayslipWorld.sha256(bytes)).isEqualTo(JsonPath.read(res, "$[0].documentSha256"));

        // each payslip stamped and delivered by PRINT; the batch audited
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.payslip where id in (?, ?) and printed_at is not null""", Integer.class,
                slipA, slipB)).isEqualTo(2);
        assertThat(ADMIN.queryForList("""
                select status || ':' || print_batch_id from pay.payslip_delivery where payslip_id in (?, ?)
                   and channel = 'PRINT'""", String.class, slipA, slipB))
                .containsOnly("PRINTED:" + batch).hasSize(2);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'PAYSLIP_PRINT'
                   and object_id = ?""", Integer.class, w.tenant(), batch)).isOne();
        // the batch is append-only
        assertThat(ADMIN.queryForObject("""
                select has_table_privilege('yhrm_app_pay', 'pay.payslip_print_batch', 'UPDATE')""", Boolean.class))
                .isFalse();

        // nothing left; list and download
        mvc.perform(post(BASE + "/runs/" + run + "/print-batches").with(as(printer)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("nothing-to-print"));
        mvc.perform(get(BASE + "/runs/" + run + "/print-list").with(as(printer)))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(BASE + "/runs/" + run + "/print-batches").with(as(printer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get(BASE + "/print-batches/" + batch + "/pdf").with(as(printer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.url").isNotEmpty());
        mvc.perform(get(BASE + "/print-batches/" + batch + "/pdf").with(as(otherPrinter)))
                .andExpect(status().isNotFound());
    }
}
