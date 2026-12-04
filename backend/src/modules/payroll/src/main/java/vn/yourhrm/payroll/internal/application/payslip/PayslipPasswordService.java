package vn.yourhrm.payroll.internal.application.payslip;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipPasswordPolicy;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipPasswordPolicy.Identifiers;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipPasswordPolicy.Violation;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher.Sealed;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher.Subject;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipPreferenceStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipPreferenceStore.Preference;
import vn.yourhrm.people.api.StatutoryIdentities;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The employee's payslip password and delivery channel on ESS (US-PAY-095, BR-PAY-102, decision P15-03), with
 * {@code pay.payslip.self} on the employment (anyone else's is not found); setting and resetting need a step-up
 * (checked by the web layer, its evidence kept in {@code step_up_ref}).
 * <p>
 * The password is checked against {@link PayslipPasswordPolicy} (the employee's birth date, identity number, tax code
 * and employee numbers come from People's {@link StatutoryIdentities}, a recorded sensitive read), sealed with the
 * person's subject key (AES-256-GCM, column {@code pdf_password}) and never returned, logged, evented or shown to HR:
 * the only thing readable is whether one is set and since when. Every set and reset is audited without any value (the
 * row audit redacts {@code _enc} columns).
 */
@Service
public class PayslipPasswordService {

    static final String PURPOSE = "pay.PAYSLIP_PASSWORD";
    static final Set<String> CHANNELS = Set.of("ESS_ONLY", "EMAIL_PDF");

    /** What the employee sees of their preference: never the password itself. */
    public record PreferenceView(UUID employmentId, boolean passwordSet, Instant passwordSetAt, String channel) {
    }

    private final PayslipPreferenceStore store;
    private final PayslipSelfService self;
    private final PayPiiCipher cipher;
    private final ObjectProvider<StatutoryIdentities> identities;
    private final ObjectProvider<AuditLog> audit;

    PayslipPasswordService(PayslipPreferenceStore store, PayslipSelfService self, PayPiiCipher cipher,
            ObjectProvider<StatutoryIdentities> identities, ObjectProvider<AuditLog> audit) {
        this.store = store;
        this.self = self;
        this.cipher = cipher;
        this.identities = identities;
        this.audit = audit;
    }

    @PayTransactional(readOnly = true)
    public PreferenceView view(UUID employmentId) {
        ProfileRow e = self.self(employmentId);
        return view(e, store.find(e.personId(), false).orElse(null));
    }

    /** Sets or replaces the password; 422 {@code payslip-password-rejected} naming the broken rules only. */
    @PayTransactional
    public PreferenceView set(UUID employmentId, String password, String stepUpRef) {
        ProfileRow e = self.self(employmentId);
        Set<Violation> broken = PayslipPasswordPolicy.check(password, identifiers(e));
        if (!broken.isEmpty()) {
            throw ApiException.unprocessable("payslip-password-rejected",
                    "The payslip password does not meet the rules: " + broken,
                    Map.of("violations", broken.stream().map(Enum::name).toList(), "minLength",
                            PayslipPasswordPolicy.MIN_LENGTH));
        }
        boolean replaced = store.find(e.personId(), true).map(Preference::passwordSet).orElse(false);
        Sealed sealed = cipher.encrypt(Subject.person(TenantContext.current().tenantId(), e.personId()),
                "pdf_password", password);
        store.setPassword(e.personId(), sealed.ciphertext(), sealed.keyVersion(), stepUpRef);
        Preference p = store.find(e.personId(), false).orElseThrow();
        record(replaced ? "PAYSLIP_PASSWORD_CHANGE" : "PAYSLIP_PASSWORD_SET", p, e, stepUpRef);
        return view(e, p);
    }

    /** Resets (clears) the password: payslips are then e-mailed as a notice with a link until a new one is set. */
    @PayTransactional
    public PreferenceView reset(UUID employmentId, String stepUpRef) {
        ProfileRow e = self.self(employmentId);
        store.find(e.personId(), true);
        if (store.clearPassword(e.personId(), stepUpRef)) {
            record("PAYSLIP_PASSWORD_RESET", store.find(e.personId(), false).orElseThrow(), e, stepUpRef);
        }
        return view(e, store.find(e.personId(), false).orElse(null));
    }

    /** The delivery channel: {@code EMAIL_PDF} (default) or {@code ESS_ONLY} (no e-mail). */
    @PayTransactional
    public PreferenceView channel(UUID employmentId, String channel) {
        ProfileRow e = self.self(employmentId);
        if (channel == null || !CHANNELS.contains(channel)) {
            throw ApiException.unprocessable("invalid-channel", "The channel must be one of " + CHANNELS);
        }
        store.setChannel(e.personId(), channel);
        return view(e, store.find(e.personId(), false).orElse(null));
    }

    Identifiers identifiers(ProfileRow e) {
        StatutoryIdentities ids = identities.getIfAvailable();
        StatutoryIdentities.Identity i = ids == null ? null
                : ids.identities(List.of(e.personId()), PURPOSE, e.legalEntityId()).get(e.personId());
        List<String> numbers = store.employeeNos(e.personId());
        return i == null ? new Identifiers(null, null, null, numbers)
                : new Identifiers(i.birthDate(), i.nationalId(), i.taxCode(), numbers);
    }

    private void record(String action, Preference p, ProfileRow e, String stepUpRef) {
        AuditLog log = audit.getIfAvailable();
        if (log != null) {
            log.record(new AuditLog.BusinessAction(action, "pay", "payslip_delivery_preference", p.id(),
                    e.legalEntityId(), Map.of("employmentId", e.employmentId().toString(), "stepUp",
                            stepUpRef == null ? "" : stepUpRef)));
        }
    }

    static PreferenceView view(ProfileRow e, Preference p) {
        return p == null ? new PreferenceView(e.employmentId(), false, null, "EMAIL_PDF")
                : new PreferenceView(e.employmentId(), p.passwordSet(), p.passwordSetAt(), p.channel());
    }
}
