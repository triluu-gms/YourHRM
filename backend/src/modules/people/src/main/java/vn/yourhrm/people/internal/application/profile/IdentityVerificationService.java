package vn.yourhrm.people.internal.application.profile;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.people.api.IdentityVerified;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.person.PersonSupport;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.PiiCipher;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * VNeID identity verification (BR-PPL-012, IN-26, Dev2 ppl-p2): sends the QR / NFC data captured by the client to the
 * {@link VneidConnector}, compares the identity it returns with the person (national id through the blind index,
 * full name accent- and case-insensitively, birth date, gender) and records status, method, level and time in
 * {@code hr.identity_verification}. Only field names are kept (D7); the person's {@code verification_status} becomes
 * VNEID_VERIFIED or MISMATCH; {@code people.IdentityVerified} is published and the check is audited. A connector
 * failure is recorded as FAILED and leaves the status unchanged.
 */
@Service
public class IdentityVerificationService {

    private static final Logger log = LoggerFactory.getLogger(IdentityVerificationService.class);
    public static final Set<String> METHODS = Set.of("VNEID_QR", "VNEID_NFC");
    public static final Set<String> CONTEXTS = Set.of("HR", "PRE_HIRE", "CHANGE_REQUEST", "ESS");

    public record VerificationView(UUID id, UUID personId, String method, int assuranceLevel, String providerCode,
            String context, String outcome, List<String> matchedFields, List<String> mismatchedFields,
            String failureReason, Instant verifiedAt, UUID requestedBy) {
    }

    private final HrDb db;
    private final PersonSupport support;
    private final PiiCipher cipher;
    private final ObjectProvider<VneidConnector> connector;
    private final HrOutbox outbox;
    private final AuditLog audit;

    public IdentityVerificationService(HrDb db, PersonSupport support, PiiCipher cipher,
            ObjectProvider<VneidConnector> connector, HrOutbox outbox, AuditLog audit) {
        this.db = db;
        this.support = support;
        this.cipher = cipher;
        this.connector = connector;
        this.outbox = outbox;
        this.audit = audit;
    }

    /** Whether a VNeID connector is configured (the screens hide the action otherwise). */
    public boolean available() {
        return connector.getIfAvailable() != null;
    }

    @HrTransactional(readOnly = true)
    public List<VerificationView> history(UUID personId) {
        support.requirePerson(PeoplePermissions.EMPLOYEE_VIEW, personId);
        return db.jdbc().sql("""
                        select * from hr.identity_verification where tenant_id = :t and person_id = :p
                         order by verified_at desc""")
                .param("t", support.tenant()).param("p", personId).query((rs, n) -> view(rs)).list();
    }

    @HrTransactional
    public VerificationView verify(UUID personId, String method, String capturedData, String context) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        return verifyTrusted(personId, method, capturedData, context == null ? "HR" : context);
    }

    /** Without a permission check: ESS self-verification (the caller is the person). */
    @HrTransactional
    public VerificationView verifyTrusted(UUID personId, String method, String capturedData, String context) {
        VneidConnector c = connector.getIfAvailable();
        if (c == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "vneid-unavailable",
                    "No VNeID connector is configured for this installation");
        }
        if (method == null || !METHODS.contains(method)) {
            throw ApiException.unprocessable("invalid-method", "The method is VNEID_QR or VNEID_NFC");
        }
        if (!CONTEXTS.contains(context)) {
            throw ApiException.unprocessable("invalid-context", "Unknown verification context " + context);
        }
        if (capturedData == null || capturedData.isBlank() || capturedData.length() > 20_000) {
            throw ApiException.unprocessable("invalid-captured-data", "The captured QR / chip data is missing or too long");
        }
        support.lockPerson(personId);
        UUID t = support.tenant();
        UUID id = Ids.newId();
        record Person(byte[] nidBidx, String fullName, LocalDate birthDate, String gender) {
        }
        Person p = db.jdbc().sql("""
                        select national_id_bidx, full_name, birth_date, gender_code from hr.person
                         where tenant_id = :t and id = :id""")
                .param("t", t).param("id", personId)
                .query((rs, n) -> new Person(rs.getBytes(1), rs.getString(2), rs.getObject(3, LocalDate.class),
                        rs.getString(4)))
                .single();
        VneidConnector.Result r;
        try {
            r = c.verify(new VneidConnector.VerifyRequest(t, id, method, capturedData));
        } catch (RuntimeException e) {
            log.warn("VNeID connector {} failed for verification {}: {}", c.code(), id, e.getClass().getSimpleName());
            r = new VneidConnector.Result(false, null, 0, null, "connector-error");
        }
        List<String> matched = new ArrayList<>();
        List<String> mismatched = new ArrayList<>();
        String outcome;
        if (!r.ok() || r.identity() == null) {
            outcome = "FAILED";
        } else {
            VneidConnector.Identity i = r.identity();
            compare("national_id", i.nationalId() != null && p.nidBidx() != null
                    && Arrays.equals(cipher.blindIndex(t, i.nationalId()), p.nidBidx()), matched, mismatched);
            compare("full_name", i.fullName() != null && p.fullName() != null
                    && fold(i.fullName()).equals(fold(p.fullName())), matched, mismatched);
            compare("birth_date", i.birthDate() != null && i.birthDate().equals(p.birthDate()), matched, mismatched);
            if (i.genderCode() != null && p.gender() != null) {
                compare("gender_code", i.genderCode().equalsIgnoreCase(p.gender()), matched, mismatched);
            }
            outcome = mismatched.isEmpty() ? "VERIFIED" : "MISMATCH";
        }
        int level = r.ok() ? Math.max(1, Math.min(2, r.level())) : 2;
        db.jdbc().sql("""
                        insert into hr.identity_verification (tenant_id, id, person_id, method, assurance_level,
                               provider_code, provider_ref, context, outcome, matched_fields, mismatched_fields,
                               failure_reason, requested_by, created_by, updated_by)
                        values (:t, :id, :p, :m, :lvl, :prov, :ref, :ctx, :out, cast(:mf as text[]), cast(:mm as text[]),
                                :fail, :a, :a, :a)""")
                .param("t", t).param("id", id).param("p", personId).param("m", method).param("lvl", (short) level)
                .param("prov", c.code()).param("ref", r.providerRef()).param("ctx", context).param("out", outcome)
                .param("mf", matched.toArray(String[]::new)).param("mm", mismatched.toArray(String[]::new))
                .param("fail", r.ok() ? null : r.failureReason()).param("a", support.actor()).update();
        if (!"FAILED".equals(outcome)) {
            db.jdbc().sql("""
                            update hr.person set verification_status = :s, version = version + 1, updated_by = :a
                             where tenant_id = :t and id = :id""")
                    .param("s", "VERIFIED".equals(outcome) ? "VNEID_VERIFIED" : "MISMATCH")
                    .param("a", support.actor()).param("t", t).param("id", personId).update();
        }
        outbox.publish(new IdentityVerified(t, personId, id, method, level, outcome, mismatched, support.today()));
        audit.record(new BusinessAction("VNEID_VERIFICATION", "hr", "person", personId, null,
                Map.of("method", method, "outcome", outcome, "context", context,
                        "mismatched", String.join(",", mismatched))));
        return find(id);
    }

    private static void compare(String field, boolean equal, List<String> matched, List<String> mismatched) {
        (equal ? matched : mismatched).add(field);
    }

    /** Accent-, case- and space-insensitive form of a Vietnamese name ("Nguyễn  Văn A" = "NGUYEN VAN A"). */
    static String fold(String name) {
        String d = Normalizer.normalize(name.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        return d.toUpperCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    private VerificationView find(UUID id) {
        return db.jdbc().sql("select * from hr.identity_verification where tenant_id = :t and id = :id")
                .param("t", support.tenant()).param("id", id).query((rs, n) -> view(rs)).single();
    }

    private static VerificationView view(ResultSet rs) throws SQLException {
        return new VerificationView(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getString("method"), rs.getInt("assurance_level"), rs.getString("provider_code"),
                rs.getString("context"), rs.getString("outcome"), strings(rs.getArray("matched_fields")),
                strings(rs.getArray("mismatched_fields")), rs.getString("failure_reason"),
                rs.getTimestamp("verified_at").toInstant(), rs.getObject("requested_by", UUID.class));
    }

    private static List<String> strings(Array a) throws SQLException {
        return a == null ? List.of() : List.of((String[]) a.getArray());
    }
}
