package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * P2C (NFR-PPL-005): {@code database/postgresql/scripts/mask_nonprod_hr.sql} refuses to run without the non-prod
 * confirmation and, scoped to one tenant, removes the P3 ciphertext and pseudonymises names of that tenant only.
 */
class MaskNonProdHrIT extends EmploymentTestSupport {

    static String script() throws Exception {
        Path p = Paths.get(System.getProperty("yhrm.db.dir", "../../../database/postgresql"), "scripts",
                "mask_nonprod_hr.sql");
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    /** On its own connection, rolled back / closed afterwards so a failed script never leaks into the pool. */
    static void run(String sql) throws Exception {
        try (Connection c = ADMIN.getDataSource().getConnection(); Statement st = c.createStatement()) {
            try {
                st.execute(sql);
            } finally {
                if (!c.getAutoCommit()) {
                    c.rollback();
                } else {
                    try (Statement r = c.createStatement()) {
                        r.execute("rollback; set yhrm.mask_confirm = ''; set yhrm.mask_tenant_id = ''; "
                                + "set yhrm.mask_salary = ''");
                    }
                }
            }
        }
    }

    UUID personOf(UUID employment) {
        return ADMIN.queryForObject("select person_id from hr.employment where id = ?", UUID.class, employment);
    }

    @Test
    void theScriptMasksOneTenantAndRefusesWithoutConfirmation() throws Exception {
        World w = employmentWorld("mask-nonprod");
        World other = employmentWorld("mask-nonprod-other");
        UUID masked = personOf(hireApproved(w, hireBody(newPerson("001095000881"), w.le(), w.unit().id(),
                w.location(), TODAY.minusDays(1), 10_000_000)));
        UUID kept = personOf(hireApproved(other, hireBody(newPerson("001095000882"), other.le(),
                other.unit().id(), other.location(), TODAY.minusDays(1), 10_000_000)));

        assertThatThrownBy(() -> run("set yhrm.mask_confirm = ''; " + script())).hasMessageContaining("Refused");

        run("set yhrm.mask_confirm = 'NON-PROD-COPY'; set yhrm.mask_tenant_id = '" + w.tenant() + "'; " + script());

        Map<String, Object> m = ADMIN.queryForMap("""
                select national_id_enc is null as no_id, national_id_last4, full_name, birth_date
                  from hr.person where id = ?""", masked);
        assertThat(m.get("no_id")).isEqualTo(true);
        assertThat(m.get("national_id_last4")).isEqualTo("0000");
        assertThat((String) m.get("full_name")).startsWith("Nhân viên Mẫu ");
        assertThat(m.get("birth_date").toString()).isEqualTo("1995-01-01");

        Map<String, Object> k = ADMIN.queryForMap("""
                select national_id_enc is null as no_id, full_name from hr.person where id = ?""", kept);
        assertThat(k.get("no_id")).isEqualTo(false);
        assertThat(k.get("full_name")).isEqualTo("Lê Bình");
    }

    BigDecimal salary(UUID employment) {
        return ADMIN.queryForObject("select base_salary_amount from hr.salary_record where employment_id = ?"
                + " and superseded_at is null order by valid_from desc limit 1", BigDecimal.class, employment);
    }

    /** PPL-P2C-15: salaries are masked by default; only yhrm.mask_salary = 'off' keeps the real amounts. */
    @Test
    void salariesAreMaskedByDefaultAndKeptOnlyWhenExplicitlyOff() throws Exception {
        World w = employmentWorld("mask-salary-default");
        World off = employmentWorld("mask-salary-off");
        UUID e1 = hireApproved(w, hireBody(newPerson("001095000883"), w.le(), w.unit().id(), w.location(),
                TODAY.minusDays(1), 10_350_000));
        UUID e2 = hireApproved(off, hireBody(newPerson("001095000884"), off.le(), off.unit().id(), off.location(),
                TODAY.minusDays(1), 10_350_000));

        run("set yhrm.mask_confirm = 'NON-PROD-COPY'; set yhrm.mask_tenant_id = '" + w.tenant() + "'; " + script());
        BigDecimal masked = salary(e1);
        assertThat(masked).isNotEqualByComparingTo("10350000");
        assertThat(masked.remainder(BigDecimal.valueOf(1_000_000))).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(masked).isBetween(new BigDecimal("8000000"), new BigDecimal("13000000"));
        assertThat(salary(e2)).as("other tenant untouched").isEqualByComparingTo("10350000");

        run("set yhrm.mask_confirm = 'NON-PROD-COPY'; set yhrm.mask_tenant_id = '" + off.tenant()
                + "'; set yhrm.mask_salary = 'off'; " + script());
        assertThat(salary(e2)).isEqualByComparingTo("10350000");
        assertThat(ADMIN.queryForObject("select national_id_enc is null from hr.person p join hr.employment e"
                + " on e.person_id = p.id where e.id = ?", Boolean.class, e2)).as("P3 masked anyway").isTrue();
    }
}
