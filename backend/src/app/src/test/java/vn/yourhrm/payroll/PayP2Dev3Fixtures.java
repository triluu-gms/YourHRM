package vn.yourhrm.payroll;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/** Shared set-up of the Payroll P2 Dev3 tests (BR-PAY-048/049/059/063/064): a tenant, legal entity, user, employees. */
final class PayP2Dev3Fixtures {

    record Ctx(UUID tenant, UUID le, TestUser admin, OrgUnit unit, String suffix) {
    }

    private final JdbcTemplate admin;
    private final TestFixtures fix;
    private final PeopleFixtures ppl;

    PayP2Dev3Fixtures(JdbcTemplate admin, TestFixtures fix) {
        this.admin = admin;
        this.fix = fix;
        this.ppl = new PeopleFixtures(admin, fix);
    }

    Ctx setup(String name, String... permissions) throws Exception {
        UUID tenant = fix.tenant(name);
        String suffix = tenant.toString().substring(24);
        UUID le = fix.legalEntity(tenant, "LE1");
        admin.update("update core.legal_entity_version set si_unit_code = 'TS0001A' where legal_entity_id = ?", le);
        SimulationIT.law(tenant);
        TestLegalParameters.define(tenant, "VSS.FORM_VERSION", Map.of("D02_LT", "595-2017", "TK1_TS", "595-2017"));
        UUID role = fix.role(tenant, "PAY_DEV3", false, permissions);
        TestUser user = fix.user(tenant, "dev3-" + suffix + "@test.local");
        fix.assign(user, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        ppl.numberSeries(tenant);
        OrgUnit unit = fix.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        return new Ctx(tenant, le, user, unit, suffix);
    }

    TestUser user(Ctx c, String code, String... permissions) {
        UUID role = fix.role(c.tenant(), code, false, permissions);
        TestUser u = fix.user(c.tenant(), code.toLowerCase() + "-" + c.suffix() + "@test.local");
        fix.assign(u, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return u;
    }

    /** An employee hired on {@code hire} at the legal entity, with a GROSS monthly salary. */
    Employee hire(Ctx c, ApplicationEventPublisher events, String last, String first, String no, LocalDate hire,
            String base) throws Exception {
        Employee e = ppl.employee(c.tenant(), c.le(), c.unit(), last, first, hire);
        SimulationIT.in(c.admin(), () -> {
            events.publishEvent(new EmployeeHired(c.tenant(), c.le(), e.personId(), e.employmentId(), hire, false,
                    "NEW", no + "-" + c.suffix(), "Nhân viên " + no, hire, null, null, "EMPLOYEE", null, null, null,
                    null, null, null, null, null, null, null, List.of()));
            events.publishEvent(new SalaryChanged(c.tenant(), c.le(), e.personId(), e.employmentId(), hire, "HIRE",
                    Ids.newId(), null, "GROSS", "MONTHLY", new BigDecimal(base), null, List.of(), null, "VND", null,
                    null, null, List.of(), "HIRE", null, hire, null, null, null, null, null, false, null, false));
            return null;
        });
        return e;
    }

    /** An OPENING SI row of the month (basis 10,000,000 unless given). */
    UUID siOpening(Ctx c, Employee e, LocalDate month, String type, String basis, String eeRate, String erRate) {
        UUID id = Ids.newId();
        BigDecimal b = new BigDecimal(basis);
        admin.update("""
                insert into pay.si_contribution (tenant_id, id, employment_id, person_id, legal_entity_id,
                       si_unit_code, contribution_month, insurance_type, source, status, basis_amount, ee_rate,
                       er_rate, ee_amount, er_amount, import_job_id)
                values (?, ?, ?, ?, ?, 'TS0001A', ?, ?, 'OPENING', 'CONTRIBUTE', ?, ?, ?, ?, ?, ?)""",
                c.tenant(), id, e.employmentId(), e.personId(), c.le(), month, type, b, new BigDecimal(eeRate),
                new BigDecimal(erRate), b.multiply(new BigDecimal(eeRate)), b.multiply(new BigDecimal(erRate)),
                Ids.newId());
        return id;
    }
}
