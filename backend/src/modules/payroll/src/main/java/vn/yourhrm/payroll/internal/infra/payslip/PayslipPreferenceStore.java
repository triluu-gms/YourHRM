package vn.yourhrm.payroll.internal.infra.payslip;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.payslip_delivery_preference} (US-PAY-095/096): one row per person, the delivery channel and the
 * encrypted PDF password (pii:P3, sealed by the caller with the person's DEK; this class never sees the plaintext).
 * Runs inside the caller's Payroll transaction.
 */
@Component
public class PayslipPreferenceStore {

    /** The preference; {@code passwordEnc} is the sealed password, to be decrypted only to encrypt a PDF. */
    public record Preference(UUID id, UUID personId, String channel, String emailTarget, byte[] passwordEnc,
            Integer keyVersion, Instant passwordSetAt, String status, String stepUpRef, int version) {

        public boolean passwordSet() {
            return passwordEnc != null;
        }
    }

    private final PayDb db;

    public PayslipPreferenceStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    public Optional<Preference> find(UUID personId, boolean forUpdate) {
        return db.jdbc().sql("""
                        select id, person_id, channel, email_target, pdf_password_enc, subject_key_version,
                               password_set_at, status, step_up_ref, version
                          from pay.payslip_delivery_preference where tenant_id = :t and person_id = :p"""
                        + (forUpdate ? " for update" : ""))
                .param("t", tenant()).param("p", personId)
                .query((rs, n) -> new Preference(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                        rs.getString("channel"), rs.getString("email_target"), rs.getBytes("pdf_password_enc"),
                        (Integer) rs.getObject("subject_key_version"), instant(rs.getObject("password_set_at",
                                OffsetDateTime.class)), rs.getString("status"), rs.getString("step_up_ref"),
                        rs.getInt("version")))
                .optional();
    }

    /** Sets (or replaces) the sealed password of the person, creating the preference if needed. */
    public void setPassword(UUID personId, byte[] sealed, int keyVersion, String stepUpRef) {
        db.jdbc().sql("""
                        insert into pay.payslip_delivery_preference (tenant_id, person_id, pdf_password_enc,
                               subject_key_version, password_set_at, password_set_by, step_up_ref, status, created_by,
                               updated_by)
                        values (:t, :p, :enc, :kv, now(), :by, :su, 'ACTIVE', :by, :by)
                        on conflict (tenant_id, person_id) do update
                           set pdf_password_enc = excluded.pdf_password_enc,
                               subject_key_version = excluded.subject_key_version, password_set_at = now(),
                               password_set_by = excluded.password_set_by, step_up_ref = excluded.step_up_ref,
                               status = 'ACTIVE', updated_by = excluded.updated_by,
                               version = pay.payslip_delivery_preference.version + 1""")
                .param("t", tenant()).param("p", personId).param("enc", sealed).param("kv", keyVersion)
                .param("by", actor()).param("su", stepUpRef).update();
    }

    /** Clears the password (reset): payslips are no longer attached until a new one is set. */
    public boolean clearPassword(UUID personId, String stepUpRef) {
        return db.jdbc().sql("""
                        update pay.payslip_delivery_preference
                           set pdf_password_enc = null, subject_key_version = null, password_set_at = null,
                               password_set_by = null, step_up_ref = :su, status = 'PASSWORD_CLEARED',
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and person_id = :p and pdf_password_enc is not null""")
                .param("su", stepUpRef).param("by", actor()).param("t", tenant()).param("p", personId).update() > 0;
    }

    /** Sets the delivery channel of the person ({@code ESS_ONLY} or {@code EMAIL_PDF}). */
    public void setChannel(UUID personId, String channel) {
        db.jdbc().sql("""
                        insert into pay.payslip_delivery_preference (tenant_id, person_id, channel, created_by,
                               updated_by)
                        values (:t, :p, :c, :by, :by)
                        on conflict (tenant_id, person_id) do update
                           set channel = excluded.channel, updated_by = excluded.updated_by,
                               version = pay.payslip_delivery_preference.version + 1
                         where pay.payslip_delivery_preference.channel <> excluded.channel""")
                .param("t", tenant()).param("p", personId).param("c", channel).param("by", actor()).update();
    }

    /** The employee numbers of the person's employments (not derivable into the password). */
    public List<String> employeeNos(UUID personId) {
        return db.jdbc().sql("""
                        select distinct employee_no from pay.employee_pay_profile
                         where tenant_id = :t and person_id = :p and employee_no is not null""")
                .param("t", tenant()).param("p", personId).query(String.class).list();
    }

    private static Instant instant(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }
}
