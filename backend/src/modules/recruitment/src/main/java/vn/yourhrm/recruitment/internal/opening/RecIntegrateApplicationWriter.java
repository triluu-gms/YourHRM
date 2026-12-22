package vn.yourhrm.recruitment.internal.opening;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.opening.CandidateCipher.Sealed;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@code // REC-INTEGRATE}: minimal intake writer until the candidate module (Dev2) publishes its intake API. Writes
 * {@code rec.candidate} (contacts encrypted P3 under the CANDIDATE subject key, blind indexes for the duplicate check),
 * {@code rec.candidate_consent_ref} (APPLICATION_PROCESSING, cached PENDING: the SaaS registry has no write API for
 * modules yet) and {@code rec.application} (no pipeline stage yet). A candidate is matched by e-mail, else phone
 * (exact blind-index match only; fuzzy matching and merge are Dev2's BR-REC-023). The CV is validated by the caller but
 * not stored: candidate files go through Core documents under Dev2's document type.
 */
@Component
class RecIntegrateApplicationWriter implements CareerApplicationIntake {

    private static final Logger log = LoggerFactory.getLogger(RecIntegrateApplicationWriter.class);

    private final RecDb db;
    private final CandidateCipher cipher;

    RecIntegrateApplicationWriter(RecDb db, CandidateCipher cipher) {
        this.db = db;
        this.cipher = cipher;
    }

    @Override
    public Receipt submit(Submission s) {
        UUID tenant = TenantContext.current().tenantId();
        String email = CandidateCipher.email(s.email());
        String phone = CandidateCipher.phone(s.phone());
        byte[] emailBidx = cipher.blindIndex(tenant, email);
        byte[] phoneBidx = cipher.blindIndex(tenant, phone);
        UUID candidate = match(tenant, emailBidx, phoneBidx).orElseGet(() -> insertCandidate(tenant, s, email, phone,
                emailBidx, phoneBidx));

        Optional<UUID> existing = db.jdbc().sql("""
                        select id from rec.application where tenant_id = :t and candidate_id = :c and job_opening_id = :o
                        """)
                .param("t", tenant).param("c", candidate).param("o", s.openingId()).query(UUID.class).optional();
        if (existing.isPresent()) {
            return new Receipt(candidate, existing.get(), true);
        }
        UUID application = db.jdbc().sql("""
                        insert into rec.application (tenant_id, candidate_id, job_opening_id, job_posting_id,
                               source_channel, is_internal, internal_employment_id, knockout_flag, screening_answers,
                               applied_at, created_by, updated_by)
                        values (:t, :c, :o, :p, :src, :internal, :emp, :ko, cast(:answers as jsonb), :at, :u, :u)
                        returning id""")
                .param("t", tenant).param("c", candidate).param("o", s.openingId()).param("p", s.postingId())
                .param("src", s.sourceChannel()).param("internal", s.internalEmploymentId() != null)
                .param("emp", s.internalEmploymentId()).param("ko", s.knockoutFlag())
                .param("answers", s.screeningAnswersJson() == null ? "[]" : s.screeningAnswersJson())
                .param("at", Timestamp.from(s.appliedAt() == null ? Instant.now() : s.appliedAt()))
                .param("u", TenantContext.current().userAccountId())
                .query(UUID.class).single();
        if (s.consentNoticeVersion() != null) {
            recordConsent(tenant, candidate);
        }
        if (s.cvContent() != null) {
            log.info("Application {}: CV {} ({} bytes) validated, not stored until the candidate document type exists",
                    application, s.cvMediaType(), s.cvContent().length);
        }
        return new Receipt(candidate, application, false);
    }

    private Optional<UUID> match(UUID tenant, byte[] emailBidx, byte[] phoneBidx) {
        if (emailBidx == null && phoneBidx == null) {
            return Optional.empty();
        }
        return db.jdbc().sql("""
                        select id from rec.candidate
                         where tenant_id = :t and status = 'ACTIVE'
                           and ((cast(:e as bytea) is not null and email_bidx = :e)
                                or (cast(:e as bytea) is null and cast(:p as bytea) is not null and phone_bidx = :p))
                         order by created_at limit 1""")
                .param("t", tenant).param("e", emailBidx).param("p", phoneBidx).query(UUID.class).optional();
    }

    private UUID insertCandidate(UUID tenant, Submission s, String email, String phone, byte[] emailBidx,
            byte[] phoneBidx) {
        UUID id = Ids.newId();
        Sealed e = cipher.encrypt(tenant, id, "email", email);
        Sealed p = cipher.encrypt(tenant, id, "phone", phone);
        int keyVersion = e != null ? e.keyVersion() : p != null ? p.keyVersion() : 1;
        String fullName = s.fullName() != null && !s.fullName().isBlank() ? s.fullName().strip()
                : String.join(" ", java.util.stream.Stream.of(s.familyName(), s.givenName())
                        .filter(x -> x != null && !x.isBlank()).toList());
        db.jdbc().sql("""
                        insert into rec.candidate (tenant_id, id, family_name, given_name, full_name, email_enc,
                               email_bidx, phone_enc, phone_bidx, phone_last4, source_channel, subject_key_version,
                               created_by, updated_by)
                        values (:t, :id, :fam, :giv, :full, :ee, :eb, :pe, :pb, :p4, :src, :kv, :u, :u)""")
                .param("t", tenant).param("id", id).param("fam", s.familyName()).param("giv", s.givenName())
                .param("full", fullName.isBlank() ? "(không tên)" : fullName)
                .param("ee", e == null ? null : e.ciphertext()).param("eb", emailBidx)
                .param("pe", p == null ? null : p.ciphertext()).param("pb", phoneBidx)
                .param("p4", phone == null ? null : phone.substring(Math.max(0, phone.length() - 4)))
                .param("src", s.sourceChannel()).param("kv", keyVersion)
                .param("u", TenantContext.current().userAccountId()).update();
        return id;
    }

    private void recordConsent(UUID tenant, UUID candidate) {
        db.jdbc().sql("""
                        insert into rec.candidate_consent_ref (tenant_id, candidate_id, purpose_code, cached_status,
                               given_at, created_by, updated_by)
                        select :t, :c, 'APPLICATION_PROCESSING', 'PENDING', now(), :u, :u
                         where not exists (select 1 from rec.candidate_consent_ref
                                            where tenant_id = :t and candidate_id = :c
                                              and purpose_code = 'APPLICATION_PROCESSING')""")
                .param("t", tenant).param("c", candidate).param("u", TenantContext.current().userAccountId())
                .update();
    }
}
