package vn.yourhrm.recruitment.hiring;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Rows of the other phase-2 slices (requisition, opening, candidate, application, offer), inserted by admin SQL as the
 * round plan prescribes, plus a tenant with an HR user holding the Dev4 permissions.
 */
final class HiringFixtures {

    record World(UUID tenant, UUID le, TestFixtures.OrgUnit unit, TestUser hr, TestUser owner) {
    }

    record Hiring(UUID requisition, UUID opening, UUID candidate, UUID application, UUID offer) {
    }

    private final JdbcTemplate admin;
    private final TestFixtures fix;

    HiringFixtures(JdbcTemplate admin, TestFixtures fix) {
        this.admin = admin;
        this.fix = fix;
    }

    World world(String slug, String... permissions) {
        UUID tenant = fix.tenant(slug);
        UUID le = fix.legalEntity(tenant, "LE1");
        TestFixtures.OrgUnit unit = fix.orgUnit(tenant, "REC", null, le, null, TestFixtures.EPOCH, null);
        UUID role = fix.role(tenant, "REC_HR", false, permissions);
        TestUser hr = fix.user(tenant, "hr-" + tenant.toString().substring(24) + "@test.local");
        fix.assign(hr, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return new World(tenant, le, unit, hr, fix.owner(tenant));
    }

    /** A requisition with one opening and one vacancy. */
    UUID[] requisition(World w, int vacancies) {
        UUID req = UUID.randomUUID();
        admin.update("""
                insert into rec.requisition (tenant_id, id, code, legal_entity_id, org_unit_id, reason, vacancies,
                       status, approved_at)
                values (?, ?, ?, ?, ?, 'NEW', ?, 'APPROVED', now())""",
                w.tenant(), req, "REQ-" + req.toString().substring(0, 8), w.le(), w.unit().id(), vacancies);
        UUID opening = UUID.randomUUID();
        admin.update("""
                insert into rec.job_opening (tenant_id, id, requisition_id, code, title_vi, vacancies, status,
                       visibility)
                values (?, ?, ?, ?, 'Kỹ sư phần mềm', ?, 'OPEN', 'PUBLIC')""",
                w.tenant(), opening, req, "JO-" + opening.toString().substring(0, 8), vacancies);
        return new UUID[] {req, opening};
    }

    UUID candidate(World w, String fullName) {
        UUID c = UUID.randomUUID();
        admin.update("""
                insert into rec.candidate (tenant_id, id, family_name, given_name, full_name, birth_date,
                       gender_code, nationality_code, source_channel)
                values (?, ?, 'Nguyễn', 'An', ?, date '1995-05-05', 'F', 'VN', 'CAREER_SITE')""",
                w.tenant(), c, fullName);
        return c;
    }

    /** A candidate who accepted an offer for a new opening (application OFFERED, offer ACCEPTED). */
    Hiring accepted(World w, String fullName) {
        UUID[] ro = requisition(w, 1);
        return acceptedFor(w, ro[0], ro[1], candidate(w, fullName), "VN");
    }

    Hiring acceptedFor(World w, UUID req, UUID opening, UUID candidate, String nationality) {
        admin.update("update rec.candidate set nationality_code = ? where tenant_id = ? and id = ?", nationality,
                w.tenant(), candidate);
        UUID app = UUID.randomUUID();
        admin.update("""
                insert into rec.application (tenant_id, id, candidate_id, job_opening_id, source_channel, status)
                values (?, ?, ?, ?, 'CAREER_SITE', 'OFFERED')""", w.tenant(), app, candidate, opening);
        UUID offer = UUID.randomUUID();
        admin.update("""
                insert into rec.offer (tenant_id, id, application_id, legal_entity_id, org_unit_id, start_date,
                       contract_type_code, probation_days, probation_pct, salary_basis, base_salary_amount,
                       sim_legal_pack_id, sim_override_version, simulated_at, status, expires_on, sent_at,
                       responded_at, is_work_permit_required)
                values (?, ?, ?, ?, ?, ?, 'DEFINITE', 60, 85, 'GROSS', 25000000, ?, 0, now(), 'ACCEPTED', ?, now(),
                        now(), ?)""",
                w.tenant(), offer, app, w.le(), w.unit().id(), LocalDate.of(2027, 2, 1), UUID.randomUUID(),
                LocalDate.of(2027, 1, 15), !"VN".equals(nationality));
        admin.update("update rec.requisition set reserved_count = reserved_count + 1 where tenant_id = ? and id = ?",
                w.tenant(), req);
        return new Hiring(req, opening, candidate, app, offer);
    }

    /** An accepted offer for an existing application, which becomes READY_TO_HIRE; reserves the vacancy. */
    UUID readyWithOffer(World w, UUID app, UUID req) {
        UUID offer = UUID.randomUUID();
        admin.update("""
                insert into rec.offer (tenant_id, id, application_id, legal_entity_id, org_unit_id, start_date,
                       contract_type_code, probation_days, probation_pct, salary_basis, base_salary_amount,
                       sim_legal_pack_id, sim_override_version, simulated_at, status, expires_on, sent_at,
                       responded_at)
                values (?, ?, ?, ?, ?, ?, 'DEFINITE', 60, 85, 'GROSS', 25000000, ?, 0, now(), 'ACCEPTED', ?, now(),
                        now())""",
                w.tenant(), offer, app, w.le(), w.unit().id(), LocalDate.of(2027, 2, 1), UUID.randomUUID(),
                LocalDate.of(2027, 1, 15));
        admin.update("""
                update rec.application set status = 'READY_TO_HIRE', preboarding_status = 'READY'
                 where tenant_id = ? and id = ?""", w.tenant(), app);
        admin.update("update rec.requisition set reserved_count = reserved_count + 1 where tenant_id = ? and id = ?",
                w.tenant(), req);
        return offer;
    }

    String applicationStatus(World w, UUID app) {
        return admin.queryForObject("select status from rec.application where tenant_id = ? and id = ?",
                String.class, w.tenant(), app);
    }
}
