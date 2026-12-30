package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.PostgresTestDatabase;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/** BR-CORE-032 (P2C Dev1): the custom-rule data scope (employee categories, grade range). */
class CustomRuleScopeIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final String PERM = "hr.employee.view";
    static final LocalDate HIRED = LocalDate.of(2024, 1, 1);

    @Test
    void aCustomRuleReachesTheEmploymentsOfItsCategoriesAndGradeRangeOnly() throws Exception {
        UUID tenant = FIX.tenant("scope-rule");
        TestUser owner = FIX.owner(tenant);
        UUID le = FIX.legalEntity(tenant, "SR-LE");
        OrgUnit unit = FIX.orgUnit(tenant, "SR-U", null, le, null, HIRED.minusYears(1), null);
        for (String code : List.of("INTERN", "OFFICIAL")) {
            ADMIN.update("insert into core.employee_category (tenant_id, code, name_vi) values (?, ?, ?)", tenant, code,
                    code);
        }
        UUID structure = Ids.newId();
        ADMIN.update("insert into core.grade_structure (tenant_id, id, code, name) values (?, ?, 'GS', 'Ngạch')",
                tenant, structure);
        UUID g1 = grade(tenant, structure, "G1", 1);
        UUID g2 = grade(tenant, structure, "G2", 2);
        UUID g5 = grade(tenant, structure, "G5", 5);

        Employee intern = employee(tenant, le, unit, "INTERN", g1);
        Employee officialLow = employee(tenant, le, unit, "OFFICIAL", g2);
        Employee officialHigh = employee(tenant, le, unit, "OFFICIAL", g5);
        // a later reclassification is not in force today
        ADMIN.update("""
                insert into hr.employment_classification (tenant_id, employment_id, employee_category_code, valid_from)
                values (?, ?, 'INTERN', ?)""", tenant, officialLow.employmentId(), LocalDate.now().plusYears(1));

        UUID role = FIX.role(tenant, "HR_RULE", false, PERM);
        TestUser hr = FIX.user(tenant, "rule-hr@test.local");
        String base = "/api/v1/core/users/" + hr.userId() + "/role-assignments";
        // validation
        mvc.perform(post(base).with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roleId\":\"" + role + "\",\"scopeType\":\"CUSTOM_RULE\"}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("scope-rule-required"));
        mvc.perform(post(base).with(as(owner)).contentType(MediaType.APPLICATION_JSON).content("""
                        {"roleId":"%s","scopeType":"CUSTOM_RULE","scopeRule":{"employeeCategoryCodes":["NOPE"]}}"""
                        .formatted(role)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-employee-category"));
        mvc.perform(post(base).with(as(owner)).contentType(MediaType.APPLICATION_JSON).content("""
                        {"roleId":"%s","scopeType":"CUSTOM_RULE","scopeRule":{"gradeMinRank":1}}""".formatted(role)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-scope-rule"));
        mvc.perform(post(base).with(as(owner)).contentType(MediaType.APPLICATION_JSON).content("""
                        {"roleId":"%s","scopeType":"TENANT","scopeRule":{"employeeCategoryCodes":["INTERN"]}}"""
                        .formatted(role)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("scope-rule-not-allowed"));

        // interns, or officials of grade rank 1..3 — two assignments, effective scope = union
        mvc.perform(post(base).with(as(owner)).contentType(MediaType.APPLICATION_JSON).content("""
                        {"roleId":"%s","scopeType":"CUSTOM_RULE","validFrom":"2020-01-01",
                         "scopeRule":{"employeeCategoryCodes":["INTERN"]}}""".formatted(role)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.scopeType").value("CUSTOM_RULE"))
                .andExpect(jsonPath("$.scopeRule.employeeCategoryCodes[0]").value("INTERN"));
        mvc.perform(post(base).with(as(owner)).contentType(MediaType.APPLICATION_JSON).content("""
                        {"roleId":"%s","scopeType":"CUSTOM_RULE","validFrom":"2020-01-01",
                         "scopeRule":{"employeeCategoryCodes":["OFFICIAL"],"gradeStructureId":"%s",
                                      "gradeMinRank":1,"gradeMaxRank":3}}""".formatted(role, structure)))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/v1/core/me/authorisation/scope").param("permission", PERM).with(as(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope.employmentIds", hasSize(2)))
                .andExpect(jsonPath("$.scope.employmentIds", containsInAnyOrder(intern.employmentId().toString(),
                        officialLow.employmentId().toString())));
        assertThat(ADMIN.queryForObject("""
                select scope_rule->>'gradeMaxRank' from core.role_assignment
                 where tenant_id = ? and user_id = ? and scope_rule->>'gradeStructureId' is not null""", String.class, tenant, hr.userId()))
                .isEqualTo("3");
        assertThat(officialHigh).isNotNull();
    }

    private static UUID grade(UUID tenant, UUID structure, String code, int rank) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into core.grade (tenant_id, id, grade_structure_id, code, name, rank_order)
                values (?, ?, ?, ?, ?, ?)""", tenant, id, structure, code, code, rank);
        return id;
    }

    private static Employee employee(UUID tenant, UUID le, OrgUnit unit, String category, UUID grade) {
        Employee e = PPL.employee(tenant, le, unit, "Nguyễn", category + grade.toString().substring(30), HIRED);
        ADMIN.update("update hr.employment set employee_category_code = ? where tenant_id = ? and id = ?", category,
                tenant, e.employmentId());
        var c = PostgresTestDatabase.container();
        var ds = new SingleConnectionDataSource(c.getJdbcUrl(), c.getUsername(), c.getPassword(), true);
        try {
            JdbcTemplate raw = new JdbcTemplate(ds);
            raw.execute("set session_replication_role = replica"); // skip the bi-temporal guard in this fixture
            raw.update("update hr.assignment set grade_id = ? where tenant_id = ? and assignment_key = ?", grade,
                    tenant, e.assignmentKey());
        } finally {
            ds.destroy();
        }
        return e;
    }
}
