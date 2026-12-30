package vn.yourhrm.recruitment.internal.privacy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Documents.DownloadLink;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.candidate.CandidateCipher;
import vn.yourhrm.recruitment.internal.hire.PreboardingService;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Candidate privacy (P-REC-12, BR-REC-059..063, NFR-REC-009):
 * <ul>
 *   <li>legal hold (BR-REC-062): suspends anonymisation and erasure while active;</li>
 *   <li>anonymisation (BR-REC-061, NFR-REC-009): destroys the candidate subject key (crypto-shred), nulls every
 *       {@code _enc} / {@code _bidx} / last4 and personal plaintext as {@code candidate_anonymised_ck} requires, the
 *       pre-boarding values, parsed CVs, screening answers, the free text of interviews, scorecards (comment and
 *       per-criterion notes), assessments (invite link, vendor reference) and offers (candidate's response comment,
 *       out-of-band justification), D-rec-int-05; ratings, scores and offer amounts stay; revokes portal links;</li>
 *   <li>retention run (local stand-in for the SaaS RetentionHandler SPI, REC-INTEGRATE): candidates past
 *       {@code retention_until}, else unsuccessful applicants inactive for {@code unsuccessful-months} (talent-pool
 *       consent: {@code talent-pool-months});</li>
 *   <li>DSR export / erase ({@link RecDataSubjectRequests});</li>
 *   <li>audited CV / ID document views (BR-REC-063) and the affected-candidate list of a breach (P15).</li>
 * </ul>
 */
@Service
public class CandidatePrivacyService {

    public record Hold(UUID id, UUID candidateId, String reason, LocalDate reviewOn, UUID placedBy, Instant placedAt,
            Instant releasedAt, UUID releasedBy, String releaseReason) {
    }

    /**
     * Result of an anonymisation: DONE, HELD (legal hold) or ALREADY. {@code retained} names what could not be removed
     * (Core documents, external calendar events); {@code calendarEvents} lists those events one by one for the DPO.
     */
    public record Anonymised(String status, List<String> cleared, List<String> retained,
            List<CalendarEventRef> calendarEvents) {

        public Anonymised(String status, List<String> cleared, List<String> retained) {
            this(status, cleared, retained, List.of());
        }
    }

    /**
     * An event the calendar connector created in the tenant's Google / Microsoft 365 calendar for one of the
     * candidate's interviews (D-rec-r2-dev2-05). The event itself carries the candidate's name and stays outside the
     * system until the SaaS calendar connector can delete it, so the DPO deletes it by hand. No candidate PII here:
     * provider, the connector's opaque event id, the interview and its slot. The organiser / calendar id is not
     * stored by Recruitment ({@code rec.interview.calendar_event_refs} keeps provider -> event id only).
     */
    public record CalendarEventRef(UUID interviewId, String provider, String externalEventId, Instant scheduledStartAt,
            Instant scheduledEndAt, String interviewStatus) {
    }

    /** What anonymisation leaves behind for the DPO: Core documents (count) and external calendar events. */
    public record Leftovers(UUID candidateId, String candidateStatus, int documents,
            List<CalendarEventRef> calendarEvents) {
    }

    public record RetentionResult(LocalDate asOf, boolean dryRun, int eligible, int applied, int held,
            List<UUID> candidates) {
    }

    public record AffectedCandidate(UUID id, String fullName, String status, Instant createdAt, boolean hasEmail,
            boolean hasPhone) {
    }

    private final RecDb db;
    private final CandidateCipher cipher;
    private final CandidateConsents consents;
    private final PreboardingService preboarding;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final Documents documents;
    private final BusinessClock clock;
    private final int unsuccessfulMonths;
    private final int talentPoolMonths;

    public CandidatePrivacyService(RecDb db, CandidateCipher cipher, CandidateConsents consents,
            PreboardingService preboarding, AuthorizationService authz, AuditLog audit, Documents documents,
            BusinessClock clock,
            @Value("${yhrm.recruitment.retention.unsuccessful-months:12}") int unsuccessfulMonths,
            @Value("${yhrm.recruitment.retention.talent-pool-months:24}") int talentPoolMonths) {
        this.db = db;
        this.cipher = cipher;
        this.consents = consents;
        this.preboarding = preboarding;
        this.authz = authz;
        this.audit = audit;
        this.documents = documents;
        this.clock = clock;
        this.unsuccessfulMonths = unsuccessfulMonths;
        this.talentPoolMonths = talentPoolMonths;
    }

    // ================================================================================================ legal hold

    @RecTransactional
    public Hold placeHold(UUID candidateId, String reason, LocalDate reviewOn) {
        requireCandidate(candidateId);
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A legal hold needs a reason");
        }
        if (activeHold(candidateId).isPresent()) {
            throw ApiException.conflict("hold-active", "The candidate is already on legal hold");
        }
        UUID id = db.jdbc().sql("""
                        insert into rec.candidate_legal_hold (tenant_id, candidate_id, reason, review_on, placed_by,
                               created_by, updated_by)
                        values (:t, :c, :r, :rv, :u, :u, :u) returning id""")
                .param("t", tenant()).param("c", candidateId).param("r", reason.strip())
                .param("rv", reviewOn == null ? clock.today().plusMonths(6) : reviewOn)
                .param("u", user()).query(UUID.class).single();
        audit.record(new BusinessAction("LEGAL_HOLD_PLACE", "rec", "candidate", candidateId, null,
                Map.of("hold", id.toString())));
        return hold(id);
    }

    @RecTransactional
    public Hold releaseHold(UUID holdId, String reason) {
        Hold h = hold(holdId);
        if (h.releasedAt() != null) {
            throw ApiException.conflict("hold-released", "The legal hold is already released");
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "Releasing a legal hold needs a reason");
        }
        db.jdbc().sql("""
                        update rec.candidate_legal_hold set released_at = now(), released_by = :u, release_reason = :r,
                               updated_by = :u, version = version + 1 where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", holdId).param("u", user()).param("r", reason.strip()).update();
        audit.record(new BusinessAction("LEGAL_HOLD_RELEASE", "rec", "candidate", h.candidateId(), null,
                Map.of("hold", holdId.toString())));
        return hold(holdId);
    }

    @RecTransactional(readOnly = true)
    public List<Hold> holds(UUID candidateId, boolean activeOnly) {
        return db.jdbc().sql(HOLD_SQL + " where tenant_id = :t and (cast(:c as uuid) is null or candidate_id = :c)"
                        + (activeOnly ? " and released_at is null" : "") + " order by placed_at desc")
                .param("t", tenant()).param("c", candidateId).query(CandidatePrivacyService::hold).list();
    }

    Optional<Hold> activeHold(UUID candidateId) {
        return db.jdbc().sql(HOLD_SQL + " where tenant_id = :t and candidate_id = :c and released_at is null")
                .param("t", tenant()).param("c", candidateId).query(CandidatePrivacyService::hold).optional();
    }

    private Hold hold(UUID id) {
        return db.jdbc().sql(HOLD_SQL + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(CandidatePrivacyService::hold).optional()
                .orElseThrow(() -> ApiException.notFound("Legal hold", id));
    }

    // ================================================================================================ anonymise

    /** Anonymises one candidate unless a legal hold is active (inside the caller's Recruitment transaction). */
    Anonymised anonymise(UUID candidateId, String trigger) {
        String status = db.jdbc().sql("select status from rec.candidate where tenant_id = :t and id = :c")
                .param("t", tenant()).param("c", candidateId).query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("Candidate", candidateId));
        if ("ANONYMISED".equals(status)) {
            return new Anonymised("ALREADY", List.of(), List.of());
        }
        if (activeHold(candidateId).isPresent()) {
            return new Anonymised("HELD", List.of(), List.of("rec.candidate (legal hold)"));
        }
        UUID t = tenant();
        List<String> cleared = new ArrayList<>();
        cipher.shred(t, candidateId);
        cleared.add("saas.subject_key CANDIDATE (destroyed)");
        db.jdbc().sql("""
                        update rec.candidate set full_name = 'ANONYMISED', family_name = null, middle_name = null,
                               given_name = null, birth_date = null, gender_code = null, email_enc = null,
                               email_bidx = null, phone_enc = null, phone_bidx = null, phone_last4 = null,
                               address_enc = null, id_doc_type = null, id_doc_enc = null, id_doc_bidx = null,
                               id_doc_last4 = null, profile = '{}'::jsonb, skills = '{}', expected_salary_amount = null,
                               expected_salary_basis = null, notice_period_days = null, employee_person_id = null,
                               employee_employment_id = null, legal_hold_reason = null, status = 'ANONYMISED',
                               anonymised_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :c""")
                .param("t", t).param("c", candidateId).param("u", user()).update();
        cleared.add("rec.candidate");
        cleared.add(count("""
                update rec.preboarding_item i set value_enc = null, value_last4 = null, rejection_reason = null
                  from rec.application a where a.tenant_id = i.tenant_id and a.id = i.application_id
                   and i.tenant_id = :t and a.candidate_id = :c""", candidateId, "rec.preboarding_item"));
        cleared.add(count("""
                update rec.application set screening_answers = '[]'::jsonb where tenant_id = :t and candidate_id = :c""",
                candidateId, "rec.application.screening_answers"));
        cleared.add(count("""
                update rec.candidate_file set parsed_enc = null where tenant_id = :t and candidate_id = :c""",
                candidateId, "rec.candidate_file.parsed_enc"));
        // scorecard free text of the candidate's interviews (ratings stay for the funnel statistics)
        cleared.add(count("""
                update rec.scorecard s set comment = null from rec.interview v, rec.application a
                 where v.tenant_id = s.tenant_id and v.id = s.interview_id and a.tenant_id = v.tenant_id
                   and a.id = v.application_id and s.tenant_id = :t and a.candidate_id = :c and s.comment is not null""",
                candidateId, "rec.scorecard.comment"));
        // D-rec-int-05: free text about the candidate in interviews, assessments and offers. Ratings, scores,
        // results and offer amounts stay: once the candidate is anonymised they no longer identify a person.
        cleared.add(count("""
                update rec.scorecard s
                   set ratings = (select coalesce(jsonb_agg(e - 'note' order by n), '[]'::jsonb)
                                    from jsonb_array_elements(s.ratings) with ordinality as r(e, n))
                  from rec.interview v, rec.application a
                 where v.tenant_id = s.tenant_id and v.id = s.interview_id and a.tenant_id = v.tenant_id
                   and a.id = v.application_id and s.tenant_id = :t and a.candidate_id = :c
                   and jsonb_path_exists(s.ratings, '$[*].note')""",
                candidateId, "rec.scorecard.ratings[].note"));
        cleared.add(count("""
                update rec.interview v set location_text = null, meeting_url = null from rec.application a
                 where a.tenant_id = v.tenant_id and a.id = v.application_id and v.tenant_id = :t
                   and a.candidate_id = :c and (v.location_text is not null or v.meeting_url is not null)""",
                candidateId, "rec.interview.location_text/meeting_url"));
        cleared.add(count("""
                update rec.assessment s set invite_url = null, external_ref = null from rec.application a
                 where a.tenant_id = s.tenant_id and a.id = s.application_id and s.tenant_id = :t
                   and a.candidate_id = :c and (s.invite_url is not null or s.external_ref is not null)""",
                candidateId, "rec.assessment.invite_url/external_ref"));
        cleared.add(count("""
                update rec.offer o set response_comment = null, response_client_ip = null from rec.application a
                 where a.tenant_id = o.tenant_id and a.id = o.application_id and o.tenant_id = :t
                   and a.candidate_id = :c and (o.response_comment is not null or o.response_client_ip is not null)""",
                candidateId, "rec.offer.response_comment/response_client_ip"));
        // offer_oob_ck needs a justification on an out-of-band offer: a marker replaces the text (the offer guard
        // admits exactly this change once the candidate is ANONYMISED, V202612241100 / V202612241400)
        cleared.add(count("""
                update rec.offer o set out_of_band_justification = 'ANONYMISED' from rec.application a
                 where a.tenant_id = o.tenant_id and a.id = o.application_id and o.tenant_id = :t
                   and a.candidate_id = :c and o.out_of_band_justification is not null
                   and o.out_of_band_justification <> 'ANONYMISED'""",
                candidateId, "rec.offer.out_of_band_justification"));
        cleared.add(count("""
                update rec.referral set relationship_code = null where tenant_id = :t and candidate_id = :c""",
                candidateId, "rec.referral.relationship_code"));
        cleared.add(count("""
                update rec.candidate_portal_token set revoked_at = now() where tenant_id = :t and candidate_id = :c
                   and revoked_at is null""", candidateId, "rec.candidate_portal_token (revoked)"));
        List<UUID> files = documentIds(candidateId);
        // D-rec-r2-dev2-05: rec.interview.calendar_event_refs is not cleared (provider + opaque id, no PII) so the DPO
        // can still find and delete the external events after the candidate is anonymised
        List<CalendarEventRef> events = calendarEvents(candidateId);
        List<String> retained = new ArrayList<>();
        if (!files.isEmpty()) {
            retained.add("core.document x" + files.size() + " (no delete API in Core's document service yet)");
        }
        if (!events.isEmpty()) {
            retained.add("external calendar event x" + events.size()
                    + " (no delete API in the SaaS calendar connector yet, D-rec-r2-dev2-05)");
        }
        audit.record(new BusinessAction("ANONYMISE", "rec", "candidate", candidateId, null,
                Map.of("trigger", trigger, "files", String.valueOf(files.size()), "calendarEvents",
                        String.valueOf(events.size()))));
        return new Anonymised("DONE", cleared, List.copyOf(retained), events);
    }

    /** DPO: what is left outside Recruitment for a candidate, before or after anonymisation (D-rec-r2-dev2-05). */
    @RecTransactional(readOnly = true)
    public Leftovers leftovers(UUID candidateId) {
        String status = db.jdbc().sql("select status from rec.candidate where tenant_id = :t and id = :c")
                .param("t", tenant()).param("c", candidateId).query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("Candidate", candidateId));
        return new Leftovers(candidateId, status, documentIds(candidateId).size(), calendarEvents(candidateId));
    }

    /** Core documents referenced by the candidate's records (Recruitment cannot delete them, D-rec-dev4-13). */
    private List<UUID> documentIds(UUID candidateId) {
        UUID t = tenant();
        return db.jdbc().sql("""
                        select document_id from rec.candidate_file where tenant_id = :t and candidate_id = :c
                        union select i.document_id from rec.preboarding_item i
                          join rec.application a on a.tenant_id = i.tenant_id and a.id = i.application_id
                         where i.tenant_id = :t and a.candidate_id = :c and i.document_id is not null
                        union select s.result_document_id from rec.assessment s
                          join rec.application a on a.tenant_id = s.tenant_id and a.id = s.application_id
                         where s.tenant_id = :t and a.candidate_id = :c and s.result_document_id is not null
                        union select d from rec.offer o
                          join rec.application a on a.tenant_id = o.tenant_id and a.id = o.application_id
                          cross join lateral (values (o.offer_letter_document_id), (o.signed_document_id)) x(d)
                         where o.tenant_id = :t and a.candidate_id = :c and d is not null""")
                .param("t", t).param("c", candidateId).query(UUID.class).list();
    }

    /**
     * External calendar events of the candidate's interviews, cancelled and rescheduled ones included (cancelEvent of
     * the connector port is not a guaranteed delete). The development stub's key {@code stub} is skipped: the stub
     * creates nothing outside the system.
     */
    private List<CalendarEventRef> calendarEvents(UUID candidateId) {
        return db.jdbc().sql("""
                        select v.id, e.key, e.value, v.scheduled_start_at, v.scheduled_end_at, v.status
                          from rec.interview v
                          join rec.application a on a.tenant_id = v.tenant_id and a.id = v.application_id
                          cross join lateral jsonb_each_text(v.calendar_event_refs) e
                         where v.tenant_id = :t and a.candidate_id = :c and e.key <> 'stub'
                           and coalesce(e.value, '') <> ''
                         order by v.scheduled_start_at nulls last, v.id, e.key""")
                .param("t", tenant()).param("c", candidateId)
                .query((rs, n) -> new CalendarEventRef(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getTimestamp(4) == null ? null : rs.getTimestamp(4).toInstant(),
                        rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant(), rs.getString(6)))
                .list();
    }

    private String count(String sql, UUID candidateId, String label) {
        int n = db.jdbc().sql(sql).param("t", tenant()).param("c", candidateId).update();
        return label + " x" + n;
    }

    /** DSR erasure: anonymise unless held; empty when the candidate is unknown. */
    @RecTransactional
    public Optional<Anonymised> eraseForRequest(UUID candidateId, String requestRef) {
        boolean exists = db.jdbc().sql("select count(*) > 0 from rec.candidate where tenant_id = :t and id = :c")
                .param("t", tenant()).param("c", candidateId).query(Boolean.class).single();
        return exists ? Optional.of(anonymise(candidateId, "DSR " + requestRef)) : Optional.empty();
    }

    /** HR / DPO: anonymise one candidate now (e.g. after a confirmed erasure outside the DSR flow). */
    @RecTransactional
    public Anonymised anonymiseNow(UUID candidateId) {
        Anonymised a = anonymise(candidateId, "MANUAL");
        if ("HELD".equals(a.status())) {
            throw ApiException.conflict("legal-hold", "The candidate is on legal hold (BR-REC-062)");
        }
        return a;
    }

    // ================================================================================================ retention

    /**
     * Candidates whose retention ended on {@code asOf}: {@code retention_until} passed, or (no retention date) no
     * application open and no activity for {@code unsuccessful-months}, {@code talent-pool-months} while the
     * talent-pool consent holds. Hired candidates are kept by this rule (their record went to People). Legal holds
     * are skipped and counted.
     */
    @RecTransactional
    public RetentionResult runRetention(LocalDate asOf, boolean dryRun) {
        LocalDate day = asOf == null ? clock.today() : asOf;
        List<Object[]> rows = db.jdbc().sql("""
                        select c.id, c.retention_until,
                               greatest(c.created_at, (select max(greatest(a.applied_at, coalesce(a.closed_at, a.applied_at)))
                                                         from rec.application a
                                                        where a.tenant_id = c.tenant_id and a.candidate_id = c.id))
                          from rec.candidate c
                         where c.tenant_id = :t and c.status <> 'ANONYMISED'
                           and (c.retention_until < :d or (c.retention_until is null and not exists (
                                 select 1 from rec.application a where a.tenant_id = c.tenant_id
                                    and a.candidate_id = c.id
                                    and a.status in ('ACTIVE','ON_HOLD','OFFERED','READY_TO_HIRE','HIRED'))))""")
                .param("t", tenant()).param("d", day)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class),
                        rs.getTimestamp(3).toInstant()})
                .list();
        Instant cutoff = day.minusMonths(unsuccessfulMonths).atStartOfDay(BusinessClock.VIETNAM).toInstant();
        Instant poolCutoff = day.minusMonths(talentPoolMonths).atStartOfDay(BusinessClock.VIETNAM).toInstant();
        List<UUID> due = new ArrayList<>();
        int held = 0;
        for (Object[] r : rows) {
            UUID id = (UUID) r[0];
            Instant last = (Instant) r[2];
            boolean expired = r[1] != null || (last.isBefore(cutoff)
                    && (last.isBefore(poolCutoff) || !consents.hasConsent(id, "TALENT_POOL")));
            if (!expired) {
                continue;
            }
            if (activeHold(id).isPresent()) {
                held++;
                continue;
            }
            due.add(id);
        }
        int applied = 0;
        if (!dryRun) {
            for (UUID id : due) {
                if ("DONE".equals(anonymise(id, "RETENTION").status())) {
                    applied++;
                }
            }
        }
        return new RetentionResult(day, dryRun, due.size() + held, applied, held, List.copyOf(due));
    }

    /** Counts of a run of the SaaS retention scheduler on one category (NFR-REC-009). */
    public record CategoryRun(long eligible, long applied, long held) {
    }

    /**
     * One category of the SaaS retention scheduler (RetentionHandler SPI, BR-SAAS-082; NFR-REC-009): candidates
     * without an open or hired application whose last activity is before {@code cutoff}. {@code CANDIDATE}: those
     * without a valid talent-pool consent, plus every candidate whose own {@code retention_until} has passed;
     * {@code CANDIDATE_TALENT_POOL}: those whose talent-pool consent still holds (BR-REC-061: ≤ 24 months). The
     * platform's legal holds ({@code held}) and Recruitment's own are skipped and counted. Anonymisation is the only
     * action (crypto-shred, never a row delete: the funnel statistics stay).
     */
    @RecTransactional
    public CategoryRun retentionCategory(String category, LocalDate cutoff, java.util.Set<UUID> held,
            boolean dryRun) {
        boolean pool = "CANDIDATE_TALENT_POOL".equals(category);
        LocalDate today = clock.today();
        List<Object[]> rows = db.jdbc().sql("""
                        select c.id, c.retention_until,
                               greatest(c.created_at, (select max(greatest(a.applied_at, coalesce(a.closed_at, a.applied_at)))
                                                         from rec.application a
                                                        where a.tenant_id = c.tenant_id and a.candidate_id = c.id))
                          from rec.candidate c
                         where c.tenant_id = :t and c.status not in ('ANONYMISED','MERGED')
                           and not exists (select 1 from rec.application a where a.tenant_id = c.tenant_id
                                              and a.candidate_id = c.id
                                              and a.status in ('ACTIVE','ON_HOLD','OFFERED','READY_TO_HIRE','HIRED'))""")
                .param("t", tenant())
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class),
                        rs.getTimestamp(3).toInstant()})
                .list();
        Instant before = cutoff.atStartOfDay(BusinessClock.VIETNAM).toInstant();
        List<UUID> due = new ArrayList<>();
        long heldCount = 0;
        for (Object[] r : rows) {
            UUID id = (UUID) r[0];
            LocalDate until = (LocalDate) r[1];
            boolean expired;
            if (pool) {
                expired = until == null && ((Instant) r[2]).isBefore(before) && consents.hasConsent(id, "TALENT_POOL");
            } else {
                expired = until != null ? until.isBefore(today)
                        : ((Instant) r[2]).isBefore(before) && !consents.hasConsent(id, "TALENT_POOL");
            }
            if (!expired) {
                continue;
            }
            if (held.contains(id) || activeHold(id).isPresent()) {
                heldCount++;
                continue;
            }
            due.add(id);
        }
        long applied = 0;
        if (!dryRun) {
            for (UUID id : due) {
                if ("DONE".equals(anonymise(id, "RETENTION").status())) {
                    applied++;
                }
            }
        }
        return new CategoryRun(due.size() + heldCount, applied, heldCount);
    }

    // ================================================================================================ DSR

    /** Every record of the candidate, P3 decrypted (the subject's own access request). */
    @RecTransactional(readOnly = true)
    public Map<String, List<Map<String, Object>>> export(UUID candidateId) {
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        List<Map<String, Object>> cand = db.jdbc().sql("""
                        select id, family_name, middle_name, given_name, full_name, birth_date, gender_code,
                               nationality_code, id_doc_type, source_channel, status, created_at, subject_key_version,
                               email_enc, phone_enc, address_enc, id_doc_enc
                          from rec.candidate where tenant_id = :t and id = :c""")
                .param("t", tenant()).param("c", candidateId).query().listOfRows();
        if (cand.isEmpty()) {
            return out;
        }
        Map<String, Object> c = new LinkedHashMap<>(cand.getFirst());
        int kv = ((Number) c.remove("subject_key_version")).intValue();
        for (String col : List.of("email_enc", "phone_enc", "address_enc", "id_doc_enc")) {
            byte[] sealed = (byte[]) c.remove(col);
            String plain = null;
            if (sealed != null) {
                try {
                    plain = cipher.decrypt(tenant(), candidateId, col.replace("_enc", ""), sealed, kv);
                } catch (RuntimeException e) {
                    plain = null;
                }
            }
            c.put(col.replace("_enc", ""), plain);
        }
        out.put("rec.candidate", List.of(c));
        out.put("rec.application", db.jdbc().sql("""
                        select a.id, o.title_vi as opening, a.source_channel, a.status, a.applied_at, a.closed_at,
                               a.hired_at
                          from rec.application a
                          join rec.job_opening o on o.tenant_id = a.tenant_id and o.id = a.job_opening_id
                         where a.tenant_id = :t and a.candidate_id = :c order by a.applied_at""")
                .param("t", tenant()).param("c", candidateId).query().listOfRows());
        out.put("rec.candidate_consent_ref", db.jdbc().sql("""
                        select purpose_code, cached_status, legal_basis_code, given_at, withdrawn_at, expires_at
                          from rec.candidate_consent_ref where tenant_id = :t and candidate_id = :c""")
                .param("t", tenant()).param("c", candidateId).query().listOfRows());
        out.put("rec.preboarding_item", preboarding.exportOf(candidateId));
        out.put("rec.candidate_file", db.jdbc().sql("""
                        select file_type, document_id, uploaded_at from rec.candidate_file
                         where tenant_id = :t and candidate_id = :c""")
                .param("t", tenant()).param("c", candidateId).query().listOfRows());
        out.put("rec.referral", db.jdbc().sql("""
                        select id, status, submitted_at from rec.referral where tenant_id = :t and candidate_id = :c""")
                .param("t", tenant()).param("c", candidateId).query().listOfRows());
        return out;
    }

    // ================================================================================================ BR-REC-063

    /**
     * A download link of a candidate file; sensitive files (health, judicial record, ID scan) need
     * {@code rec.candidate_document.view_sensitive}. Every view is audited ({@code VIEW_DOCUMENT}).
     */
    @RecTransactional(readOnly = true)
    public DownloadLink documentLink(UUID candidateId, UUID fileId) {
        Map<String, Object> f = db.jdbc().sql("""
                        select document_id, file_type, is_sensitive from rec.candidate_file
                         where tenant_id = :t and candidate_id = :c and id = :f""")
                .param("t", tenant()).param("c", candidateId).param("f", fileId).query().listOfRows().stream()
                .findFirst().orElseThrow(() -> ApiException.notFound("Candidate file", fileId));
        boolean sensitive = (Boolean) f.get("is_sensitive");
        if (sensitive && !authz.can(RecruitmentPermissions.CANDIDATE_DOCUMENT_VIEW_SENSITIVE,
                AuthorizationTarget.tenant())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "sensitive-document",
                    "Health, judicial-record and ID files need " + RecruitmentPermissions.CANDIDATE_DOCUMENT_VIEW_SENSITIVE);
        }
        UUID documentId = (UUID) f.get("document_id");
        audit.record(new BusinessAction(sensitive ? "VIEW_SENSITIVE_DOCUMENT" : "VIEW_DOCUMENT", "rec",
                "candidate_file", fileId, null, Map.of("candidate", candidateId.toString(), "fileType",
                        (String) f.get("file_type"))));
        return documents.trustedLink(documentId, null);
    }

    // ================================================================================================ P15

    /** Candidates whose records existed in the window of a breach (P15, C-12), for the DPO's notification. */
    @RecTransactional(readOnly = true)
    public List<AffectedCandidate> affected(Instant createdBefore, Instant activeSince) {
        List<AffectedCandidate> list = db.jdbc().sql("""
                        select id, full_name, status, created_at, email_enc is not null, phone_enc is not null
                          from rec.candidate where tenant_id = :t and created_at < :b
                           and (status <> 'ANONYMISED' or anonymised_at >= :s) order by created_at""")
                .param("t", tenant()).param("b", java.sql.Timestamp.from(createdBefore))
                .param("s", java.sql.Timestamp.from(activeSince))
                .query((rs, n) -> new AffectedCandidate(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getString(3), rs.getTimestamp(4).toInstant(), rs.getBoolean(5), rs.getBoolean(6)))
                .list();
        audit.record(new BusinessAction("EXPORT", "rec", "candidate", null, null,
                Map.of("purpose", "BREACH_AFFECTED_LIST", "count", String.valueOf(list.size()))));
        return list;
    }

    // ================================================================================================ internals

    private void requireCandidate(UUID candidateId) {
        db.jdbc().sql("select id from rec.candidate where tenant_id = :t and id = :c").param("t", tenant())
                .param("c", candidateId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Candidate", candidateId));
    }

    private static final String HOLD_SQL = """
            select id, candidate_id, reason, review_on, placed_by, placed_at, released_at, released_by, release_reason
              from rec.candidate_legal_hold""";

    private static Hold hold(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Hold(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getObject(4, LocalDate.class), rs.getObject(5, UUID.class), rs.getTimestamp(6).toInstant(),
                rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant(), rs.getObject(8, UUID.class),
                rs.getString(9));
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
