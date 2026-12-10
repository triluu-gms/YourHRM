package vn.yourhrm.payroll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-087 on Core's side (IF-PAY-P-20 / C-16): a statutory attribute of a legal entity or location cannot change
 * with effect inside a period Payroll has locked (APPROVED / PAID / CLOSED run); other attributes and changes after
 * the locked period are accepted.
 */
class CorePayrollLockIT extends IntegrationTest {

    @BeforeAll
    static void adminUnits() {
        ADMIN.update("""
                insert into core.admin_unit (admin_unit_code, level, name_vi, valid_from) values
                  ('IT-LCK-1', 'COMMUNE', 'Phường khóa 1', date '2025-07-01'),
                  ('IT-LCK-2', 'COMMUNE', 'Phường khóa 2', date '2025-07-01')
                on conflict do nothing""");
    }

    static String leAttrs(String siUnitCode, String repName) {
        return """
                {"legalNameVi":"Công ty TNHH Khóa","taxCode":"0630000001","siUnitCode":"%s",
                 "adminUnitCode":"IT-LCK-1","addressLine":"1 Tràng Tiền","legalRepName":"%s",
                 "legalRepTitle":"Giám đốc","fiscalYearStartMonth":1,"taxAuthorityCode":"CT-HN"}"""
                .formatted(siUnitCode, repName);
    }

    static String locationAttrs(String name, String adminUnit) {
        return """
                {"name":"%s","locationType":"BRANCH","adminUnitCode":"%s","addressLine":"2 Lê Lợi",
                 "timeZone":"Asia/Ho_Chi_Minh"}""".formatted(name, adminUnit);
    }

    private UUID created(TestUser user, String path, String json) throws Exception {
        return UUID.fromString(JsonPath.read(mvc.perform(post(path).with(as(user))
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id"));
    }

    private ResultActions change(TestUser user, String kind, UUID id, String effectiveFrom, String attributes)
            throws Exception {
        int version = ADMIN.queryForObject("select version from core." + kind + " where id = ?", Integer.class, id);
        String resource = "location".equals(kind) ? "locations" : "legal-entities";
        return mvc.perform(post("/api/v1/core/" + resource + "/" + id + "/versions").with(as(user))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"effectiveFrom\":\"" + effectiveFrom + "\",\"attributes\":" + attributes
                        + ",\"version\":" + version + "}"));
    }

    @Test
    void statutoryChangesInsideALockedPeriodAreRefused() throws Exception {
        UUID tenant = FIX.tenant("core-pay-lock");
        TestUser owner = FIX.owner(tenant);
        UUID le = created(owner, "/api/v1/core/legal-entities", """
                {"code":"LCK","validFrom":"2026-01-01","attributes":%s}""".formatted(leAttrs("TA0001A", "Nguyễn A")));
        UUID location = created(owner, "/api/v1/core/locations", """
                {"code":"HN","legalEntityId":"%s","validFrom":"2026-01-01","attributes":%s}"""
                .formatted(le, locationAttrs("Chi nhánh HN", "IT-LCK-1")));

        UUID group = Ids.newId();
        ADMIN.update("""
                insert into pay.pay_group (tenant_id, id, code, name, legal_entity_id, pay_day, std_day_value)
                values (?, ?, 'VP', 'Văn phòng', ?, 5, 26)""", tenant, group, le);
        LocalDate start = LocalDate.of(2026, 3, 1);
        UUID period = RunFixtures.period(ADMIN, tenant, group, start, start.withDayOfMonth(31));
        RunFixtures.run(ADMIN, tenant, group, period, le, "APPROVED");

        // the BHXH unit code from 15/03 falls in March, which is locked
        change(owner, "legal_entity", le, "2026-03-15", leAttrs("TB0002B", "Nguyễn A"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("payroll-period-locked"))
                .andExpect(jsonPath("$.lockedThrough").value("2026-03-31"))
                .andExpect(jsonPath("$.attributes[0]").value("siUnitCode"));
        // a non-statutory change in the locked period is fine, as is the statutory change after it
        change(owner, "legal_entity", le, "2026-03-15", leAttrs("TA0001A", "Trần B")).andExpect(status().isOk());
        change(owner, "legal_entity", le, "2026-04-01", leAttrs("TB0002B", "Trần B")).andExpect(status().isOk());

        // the location's admin unit (region of the minimum wage) follows the same rule
        change(owner, "location", location, "2026-03-20", locationAttrs("Chi nhánh HN", "IT-LCK-2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("payroll-period-locked"))
                .andExpect(jsonPath("$.attributes[0]").value("adminUnitCode"));
        change(owner, "location", location, "2026-03-20", locationAttrs("Chi nhánh Hà Nội", "IT-LCK-1"))
                .andExpect(status().isOk());
        change(owner, "location", location, "2026-04-01", locationAttrs("Chi nhánh Hà Nội", "IT-LCK-2"))
                .andExpect(status().isOk());
    }
}
