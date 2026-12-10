package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;

/**
 * BR-CORE-030 end to end over the Phase-1 bus: People's {@code people.EmployeeHired} (preview on approval, final on
 * the hire date) reaches Core's {@code core.UserLifecycle}, which prepares the user account with the person's work
 * e-mail as login (People's {@code WorkEmails} SPI) and activates it on the hire date.
 */
class HireUserProvisioningIT extends EmploymentTestSupport {

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker worker;

    private void deliverAll() {
        for (int i = 0; i < 5; i++) {
            relay.drain(1000);
            worker.drain(1000);
        }
    }

    private static Map<String, Object> userOf(UUID tenant, UUID person) {
        return ADMIN.queryForMap("""
                select u.login, u.status, u.employment_id, ue.status as link_status
                  from core.user_account u
                  join core.user_employment ue on ue.tenant_id = u.tenant_id and ue.user_account_id = u.id
                 where u.tenant_id = ? and u.person_id = ?""", tenant, person);
    }

    @Test
    void anApprovedHirePreparesTheAccountAndTheHireDateActivatesIt() throws Exception {
        World w = employmentWorld("hire-user");
        ADMIN.update("insert into core.setting_value (tenant_id, setting_key, value) "
                + "values (?, 'core.auto_create_user', 'true')", w.tenant());
        LocalDate hireDate = TODAY.plusDays(10);
        UUID employment = hire(w, hireBody(newPerson("001095000777"), w.le(), w.unit().id(), w.location(), hireDate,
                10_000_000));
        UUID person = ADMIN.queryForObject("select person_id from hr.employment where id = ?", UUID.class, employment);
        ADMIN.update("""
                insert into hr.person_contact (tenant_id, person_id, contact_type, contact_value, is_primary)
                values (?, ?, 'WORK_EMAIL', 'Binh.Le@Corp.vn', true)""", w.tenant(), person);

        decide(w.approver(), employment, "APPROVE");
        deliverAll();
        assertThat(userOf(w.tenant(), person)).containsEntry("login", "binh.le@corp.vn")
                .containsEntry("status", "INVITED").containsEntry("link_status", "PREVIEW")
                .containsEntry("employment_id", employment);
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.inbox_message where tenant_id = ? and consumer = 'core.UserLifecycle'
                   and status = 'PROCESSED'""", Integer.class, w.tenant())).isOne();

        daily(w, hireDate);
        deliverAll();
        assertThat(userOf(w.tenant(), person)).containsEntry("status", "ACTIVE").containsEntry("link_status", "ACTIVE");
        assertThat(ADMIN.queryForList("""
                select payload ->> 'status' from core.outbox_event o
                  join core.user_account u on u.id = o.aggregate_id
                 where o.tenant_id = ? and o.event_type = 'core.UserStatusChanged' and u.person_id = ?
                 order by o.occurred_at, o.id""", String.class, w.tenant(), person)).containsExactly("INVITED", "ACTIVE");
    }
}
