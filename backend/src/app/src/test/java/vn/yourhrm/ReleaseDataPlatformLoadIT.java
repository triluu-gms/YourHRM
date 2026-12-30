package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.application.holiday.HolidayPackRelease;
import vn.yourhrm.attendance.internal.domain.holiday.VnHolidayPack.Line;
import vn.yourhrm.shared.common.masterdata.ReleaseCsv;
import vn.yourhrm.support.PostgresTestDatabase;

/**
 * The DRAFT release files load with the platform role exactly as the release job would (X5 / Q7), each inside a
 * transaction that is rolled back: the shared test database never keeps draft legal data.
 */
class ReleaseDataPlatformLoadIT {

    static Path releaseData() {
        return Paths.get(System.getProperty("yhrm.release-data.dir", "../../../database/postgresql/release-data"));
    }

    /** The holiday pack fits att.holiday_calendar / holiday_date (sentinel tenant, policy platform_global). */
    @Test
    void holidayPackLoadsIntoThePlatformTemplate() throws Exception {
        List<Line> lines = HolidayPackRelease.parse(
                ReleaseCsv.read(releaseData().resolve("att/vn-public-holidays-2026-2030.DRAFT.csv")));
        String sql = HolidayPackRelease.upsertSql("VN_DRAFT_IT", "Lịch lễ VN (dự thảo)", "VN holidays (draft)", lines,
                true);
        DataSource ds = PostgresTestDatabase.platform().getDataSource();
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            c.setAutoCommit(false);
            try {
                st.execute(sql);
                st.execute(sql);   // re-runnable (upsert)
                try (ResultSet rs = st.executeQuery("""
                        select count(*), count(*) filter (where holiday_code = 'TET_AL'),
                               min(holiday_date), max(holiday_date)
                          from att.holiday_date d join att.holiday_calendar c
                            on c.tenant_id = d.tenant_id and c.id = d.calendar_id
                         where c.code = 'VN_DRAFT_IT' and c.source = 'PLATFORM_TEMPLATE'""")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(55);
                    assertThat(rs.getInt(2)).isEqualTo(25);
                    assertThat(rs.getString(3)).isEqualTo("2026-01-01");
                    assertThat(rs.getString(4)).isEqualTo("2030-09-03");
                }
            } finally {
                c.rollback();
            }
        }
    }

    /** The 54 ethnic groups of the release file fit core.code_value (NOT NULL label_en) as the platform role. */
    @Test
    void ethnicityFileLoadsAsGlobalCodeValues() throws Exception {
        var contents = vn.yourhrm.core.internal.application.MasterDataReleaseFiles.read(releaseData().resolve("core"));
        DataSource ds = PostgresTestDatabase.platform().getDataSource();
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try {
                for (var l : contents.codeLists()) {
                    try (var ps = c.prepareStatement("""
                            insert into core.code_list (list_code, name_vi, name_en, is_tenant_extensible, is_statutory,
                                   owner_module) values (?, ?, ?, ?, ?, ?)
                            on conflict (list_code) do update set name_vi = excluded.name_vi""")) {
                        ps.setString(1, l.listCode());
                        ps.setString(2, l.nameVi());
                        ps.setString(3, l.nameEn());
                        ps.setBoolean(4, l.tenantExtensible());
                        ps.setBoolean(5, l.statutory());
                        ps.setString(6, l.ownerModule());
                        ps.executeUpdate();
                    }
                }
                for (var v : contents.codeValues()) {
                    try (var ps = c.prepareStatement("""
                            insert into core.code_value (tenant_id, list_code, value_code, label_vi, label_en, sort_order,
                                   attributes, is_active)
                            values (sys.global_tenant_id(), ?, ?, ?, ?, ?, jsonb_build_object('gso_code', ?::text), ?)
                            on conflict (tenant_id, list_code, value_code) do update set label_vi = excluded.label_vi,
                               label_en = excluded.label_en""")) {
                        ps.setString(1, v.listCode());
                        ps.setString(2, v.valueCode());
                        ps.setString(3, v.labelVi());
                        ps.setString(4, v.labelEn());
                        ps.setInt(5, v.sortOrder());
                        ps.setString(6, String.valueOf(v.attributes().get("gso_code")));
                        ps.setBoolean(7, v.active());
                        ps.executeUpdate();
                    }
                }
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("""
                        select count(*) from core.code_value
                         where tenant_id = sys.global_tenant_id() and list_code = 'ETHNICITY'
                           and value_code ~ '^[0-9]{2}$'""")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(54);
                }
            } finally {
                c.rollback();
            }
        }
    }

    /** Migration V202612211100: the platform role may write global code values (the 54 ethnic groups) only. */
    @Test
    void platformRoleWritesGlobalCodeValues() throws Exception {
        DataSource ds = PostgresTestDatabase.platform().getDataSource();
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            c.setAutoCommit(false);
            try {
                st.execute("""
                        insert into core.code_list (list_code, name_vi, name_en, is_tenant_extensible, is_statutory,
                               owner_module) values ('ETHNICITY_IT', 'Dân tộc', 'Ethnicity', false, true, 'hr')
                        on conflict (list_code) do nothing""");
                assertThat(st.executeUpdate("""
                        insert into core.code_value (tenant_id, list_code, value_code, label_vi, label_en, sort_order)
                        values (sys.global_tenant_id(), 'ETHNICITY_IT', '01', 'Kinh', 'Kinh', 1)""")).isEqualTo(1);
            } finally {
                c.rollback();
            }
            try {
                st.execute("""
                        insert into core.code_value (tenant_id, list_code, value_code, label_vi, label_en, sort_order)
                        values ('01900000-0000-7000-8000-000000000001', 'ETHNICITY', 'XX', 'x', 'x', 1)""");
                c.commit();
                throw new AssertionError("a tenant row was accepted");
            } catch (java.sql.SQLException expected) {
                assertThat(expected.getMessage()).containsAnyOf("row-level security", "violates");
                c.rollback();
            }
        }
    }
}
