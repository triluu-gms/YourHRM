package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import vn.yourhrm.core.api.EmploymentPlacements;
import vn.yourhrm.core.api.UserDirectory;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.OrgPositionTestBeans;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/** CORE-P2-41: user lookup for pickers (any signed-in user, active users only, minimal fields, accent-insensitive). */
@Import(OrgPositionTestBeans.class)
class UserLookupIT extends IntegrationTest {

    @Autowired
    UserDirectory directory;

    static TestUser named(UUID tenant, String login, String displayName, String status) {
        TestUser u = FIX.user(tenant, login);
        ADMIN.update("update core.user_account set display_name = ?, status = ?, email = ? where id = ?", displayName,
                status, login, u.userId());
        return u;
    }

    @Test
    void anySignedInUserFindsActiveColleaguesByNameWithoutPersonalData() throws Exception {
        UUID tenant = FIX.tenant("ulookup");
        UUID le = FIX.legalEntity(tenant, "LE");
        OrgUnit sales = FIX.orgUnit(tenant, "SALES", null, le, null, LocalDate.of(2020, 1, 1), null);
        UUID job = Ids.newId();
        ADMIN.update("insert into core.job_title (tenant_id, id, code, name_vi) values (?, ?, 'REP', 'Nhân viên KD')",
                tenant, job);
        TestUser an = named(tenant, "an@test.local", "Nguyễn Văn An", "ACTIVE");
        UUID employment = UUID.randomUUID();
        ADMIN.update("update core.user_account set employment_id = ? where id = ?", employment, an.userId());
        OrgPositionTestBeans.PLACEMENTS.put(employment, new EmploymentPlacements.Placement(job, sales.id()));
        TestUser binh = named(tenant, "binh@test.local", "Nguyễn Văn Bình", "ACTIVE");
        named(tenant, "cu@test.local", "Nguyễn Văn Cũ", "DEACTIVATED");
        named(tenant, "former@test.local", "Nguyễn Văn Former", "FORMER_EMPLOYEE");
        TestUser nhien = named(tenant, "nhien@test.local", "An Nhiên", "ACTIVE");
        TestUser hoa = named(tenant, "hoa@test.local", "Đặng Thị Hoa", "ACTIVE");
        UUID other = FIX.tenant("ulookup-x");
        named(other, "x@test.local", "Nguyễn Văn Xa", "ACTIVE");
        // a signed-in user without any permission
        TestUser caller = named(tenant, "caller@test.local", "Người Gọi", "ACTIVE");

        mvc.perform(get("/api/v1/core/users/lookup?q=nguyen van").with(as(caller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].userId").value(an.userId().toString()))
                .andExpect(jsonPath("$[0].displayName").value("Nguyễn Văn An"))
                .andExpect(jsonPath("$[0].jobTitleName").value("Nhân viên KD"))
                .andExpect(jsonPath("$[0].orgUnitName").exists())
                .andExpect(jsonPath("$[0].login").doesNotExist())
                .andExpect(jsonPath("$[0].email").doesNotExist())
                .andExpect(jsonPath("$[0].employmentId").doesNotExist())
                .andExpect(jsonPath("$[1].userId").value(binh.userId().toString()))
                .andExpect(jsonPath("$[1].jobTitleName").doesNotExist());
        // names starting with the query come first
        mvc.perform(get("/api/v1/core/users/lookup?q=AN").with(as(caller)))
                .andExpect(jsonPath("$", hasSize(4)))   // "An Nhiên", then "…Văn An", "…Văn Bình", "Đặng…" by name
                .andExpect(jsonPath("$[0].userId").value(nhien.userId().toString()));
        // đ / Đ folds to d
        mvc.perform(get("/api/v1/core/users/lookup?q=dang thi").with(as(caller)))
                .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].userId").value(hoa.userId().toString()));
        // too short, wildcards, no match
        mvc.perform(get("/api/v1/core/users/lookup?q=a").with(as(caller))).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get("/api/v1/core/users/lookup?q=%25%25").with(as(caller))).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get("/api/v1/core/users/lookup?q=__").with(as(caller))).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get("/api/v1/core/users/lookup").with(as(caller))).andExpect(jsonPath("$", hasSize(0)));
        // not signed in
        mvc.perform(get("/api/v1/core/users/lookup?q=nguyen")).andExpect(status().isUnauthorized());

        // the Java API: find() labels any status
        var found = TenantContext.callWith(new TenantContext(tenant, null, "people", "t", null),
                () -> directory.find(List.of(an.userId(), binh.userId(), UUID.randomUUID())));
        assertThat(found).containsOnlyKeys(an.userId(), binh.userId());
        assertThat(found.get(an.userId()).orgUnitName()).isNotBlank();
        assertThat(found.get(an.userId()).active()).isTrue();
    }

    @Test
    void resultsAreLimited() throws Exception {
        UUID tenant = FIX.tenant("ulookup-lim");
        for (int i = 0; i < 55; i++) {
            named(tenant, "u" + i + "@test.local", "Trần Thị Mẫu %02d".formatted(i), "ACTIVE");
        }
        TestUser caller = named(tenant, "caller@test.local", "Người Gọi", "ACTIVE");
        mvc.perform(get("/api/v1/core/users/lookup?q=tran thi").with(as(caller))).andExpect(jsonPath("$", hasSize(20)));
        mvc.perform(get("/api/v1/core/users/lookup?q=tran thi&limit=5").with(as(caller)))
                .andExpect(jsonPath("$", hasSize(5)))
                .andExpect(jsonPath("$[0].displayName").value("Trần Thị Mẫu 00"));
        mvc.perform(get("/api/v1/core/users/lookup?q=tran thi&limit=500").with(as(caller)))
                .andExpect(jsonPath("$", hasSize(50)));
    }
}
