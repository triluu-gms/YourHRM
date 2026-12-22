package vn.yourhrm.recruitment.internal.privacy;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Candidate consent (BR-REC-059, C21/C22): {@code rec.candidate_consent_ref.purpose_code} (APPLICATION_PROCESSING,
 * TALENT_POOL, GROUP_SHARING, REFERRAL_CONTACT) maps to the SaaS registry purpose {@code rec.<purpose lower case>}
 * (registry purpose codes start with the module code). Every processing decision asks the registry
 * ({@link #hasConsent}); without a registry the answer is no (fail closed). {@code cached_status} is only a hint.
 */
@Component
public class CandidateConsents {

    public static final List<String> PURPOSES = List.of("APPLICATION_PROCESSING", "TALENT_POOL", "GROUP_SHARING",
            "REFERRAL_CONTACT");

    private final RecDb db;
    private final ObjectProvider<ConsentChecks> checks;
    private final BusinessClock clock;

    public CandidateConsents(RecDb db, ObjectProvider<ConsentChecks> checks, BusinessClock clock) {
        this.db = db;
        this.checks = checks;
        this.clock = clock;
    }

    /** Registry purpose code of a candidate purpose, e.g. {@code rec.referral_contact}. */
    public static String registryCode(String purpose) {
        return "rec." + purpose.toLowerCase(Locale.ROOT);
    }

    /** Candidate purpose of a registry code, or null when it is not a Recruitment purpose. */
    public static String purposeOf(String registryCode) {
        if (registryCode == null || !registryCode.startsWith("rec.")) {
            return null;
        }
        String p = registryCode.substring(4).toUpperCase(Locale.ROOT);
        return PURPOSES.contains(p) ? p : null;
    }

    public boolean hasConsent(UUID candidateId, String purpose) {
        ConsentChecks c = checks.getIfAvailable();
        return c != null && c.hasConsent(TenantContext.current().tenantId(), ConsentChecks.CANDIDATE, candidateId,
                registryCode(purpose), clock.now());
    }

    /**
     * Records a registry change on the reference (saas.ConsentChanged): GIVEN or WITHDRAWN, keyed by the consent
     * record; a missing reference is created. Returns false when nothing changed.
     */
    public boolean changed(UUID candidateId, UUID consentId, String purpose, String status, Instant at) {
        UUID tenant = TenantContext.current().tenantId();
        boolean exists = db.jdbc().sql("select count(*) > 0 from rec.candidate where tenant_id = :t and id = :c")
                .param("t", tenant).param("c", candidateId).query(Boolean.class).single();
        if (!exists) {
            return false;
        }
        String cached = "GIVEN".equals(status) ? "GIVEN" : "WITHDRAWN".equals(status) ? "WITHDRAWN" : "EXPIRED";
        java.sql.Timestamp ts = java.sql.Timestamp.from(at == null ? clock.now() : at);
        java.sql.Timestamp given = "GIVEN".equals(cached) ? ts : null;
        java.sql.Timestamp withdrawn = "WITHDRAWN".equals(cached) ? ts : null;
        int n = db.jdbc().sql("""
                        update rec.candidate_consent_ref
                           set cached_status = :s, consent_record_id = :rid,
                               given_at = coalesce(:given, given_at),
                               withdrawn_at = coalesce(:withdrawn, withdrawn_at),
                               synced_at = now(), version = version + 1
                         where tenant_id = :t and id = (
                               select id from rec.candidate_consent_ref where tenant_id = :t and candidate_id = :c
                                  and purpose_code = :p
                                order by (consent_record_id = :rid) desc nulls last, created_at desc limit 1)""")
                .param("t", tenant).param("c", candidateId).param("p", purpose).param("s", cached)
                .param("rid", consentId).param("given", given).param("withdrawn", withdrawn).update();
        if (n == 0) {
            db.jdbc().sql("""
                            insert into rec.candidate_consent_ref (tenant_id, candidate_id, purpose_code,
                                   consent_record_id, cached_status, given_at, withdrawn_at)
                            values (:t, :c, :p, :rid, :s, :given, :withdrawn)""")
                    .param("t", tenant).param("c", candidateId).param("p", purpose).param("rid", consentId)
                    .param("s", cached).param("given", given).param("withdrawn", withdrawn).update();
        }
        return true;
    }

    /**
     * A PENDING reference for {@code purpose} unless the candidate already has one (any status): the consent was asked
     * for (career site notice, board import, referral) and the registry's ConsentChanged confirms it. Returns true when
     * a reference was created.
     */
    public boolean pending(UUID candidateId, String purpose) {
        UUID user = TenantContext.current().userAccountId();
        return db.jdbc().sql("""
                        insert into rec.candidate_consent_ref (tenant_id, candidate_id, purpose_code, cached_status,
                               created_by, updated_by)
                        select :t, :c, :p, 'PENDING', :u, :u
                         where not exists (select 1 from rec.candidate_consent_ref
                                            where tenant_id = :t and candidate_id = :c and purpose_code = :p)""")
                .param("t", TenantContext.current().tenantId()).param("c", candidateId).param("p", purpose)
                .param("u", user).update() > 0;
    }
}
