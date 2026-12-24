package vn.yourhrm.payroll;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Payroll runs written straight into {@code pay.payroll_run} with a given status (run orchestration, EP-PAY-04, is
 * built elsewhere): enough stamps for the status CHECKs, an empty shared config snapshot.
 */
public final class RunFixtures {

    private RunFixtures() {
    }

    /** A pay period of {@code group} ({@code end} inclusive). */
    public static UUID period(JdbcTemplate admin, UUID tenant, UUID group, LocalDate start, LocalDate end) {
        UUID id = Ids.newId();
        admin.update("""
                insert into pay.pay_period (tenant_id, id, pay_group_id, period_month, period_start, period_end,
                       pay_date, std_day_method, std_day_value)
                values (?, ?, ?, ?, ?, ?, ?, 'FIXED_DAYS', 26)""", tenant, id, group, end.withDayOfMonth(1), start,
                end, end.plusDays(5));
        return id;
    }

    /** A run of {@code period} in {@code status} (DRAFT, SUBMITTED, APPROVED, PAID, CLOSED ...). */
    public static UUID run(JdbcTemplate admin, UUID tenant, UUID group, UUID period, UUID le, String status) {
        String payload = "{\"fixture\":\"" + Ids.newId() + "\"}";
        String sha;
        try {
            sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        UUID snapshot = admin.queryForObject("""
                insert into pay.run_config_snapshot (tenant_id, config_sha256, legal_pack_id, legal_pack_version,
                       config_version, payload)
                values (?, ?, ?, 1, 'it', cast(? as jsonb)) returning id""", UUID.class, tenant, sha, Ids.newId(),
                payload);
        LocalDate month = admin.queryForObject("select period_month from pay.pay_period where tenant_id = ? and id = ?",
                LocalDate.class, tenant, period);
        boolean submitted = List.of("SUBMITTED", "APPROVED", "PAID", "CLOSED", "UNLOCKED").contains(status);
        boolean approved = List.of("APPROVED", "PAID", "CLOSED").contains(status);
        String phase = "DRAFT".equals(status) ? "NONE" : "DONE";
        UUID run = Ids.newId();
        admin.update("""
                insert into pay.payroll_run (tenant_id, id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, calc_mode, status, calc_phase, tax_month, config_snapshot_id,
                       legal_pack_id, legal_pack_version, override_version, config_version, code_version,
                       people_watermark, submitted_at, approved_at, paid_at, unlock_seq, unlocked_at)
                values (?, ?, ?, ?, ?, ?, ?, 'OFFCYCLE', 'FINAL', ?, ?, ?, ?, ?, 1, 0, 'it', 'it', now(),
                        case when ? then now() end, case when ? then now() end,
                        case when ? in ('PAID','CLOSED') then now() end,
                        case when ? = 'UNLOCKED' then 1 else 0 end, case when ? = 'UNLOCKED' then now() end)""",
                tenant, run, "R-" + run.toString().substring(24), group, period, le, month, status, phase, month,
                snapshot, Ids.newId(), submitted, approved, status, status, status);
        return run;
    }
}
