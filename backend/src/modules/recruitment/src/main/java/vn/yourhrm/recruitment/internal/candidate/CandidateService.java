package vn.yourhrm.recruitment.internal.candidate;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.candidate.CandidateCipher.Sealed;
import vn.yourhrm.recruitment.internal.candidate.PersonMatchPort.MatchQuery;
import vn.yourhrm.recruitment.internal.candidate.PersonMatchPort.PersonMatch;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.application.HandoffCodes;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Candidate profiles (BR-REC-020/021/023/025; NFR-REC-008/010). One profile per person per tenant: an exact e-mail or
 * identity-document match refuses a second profile (409 {@code duplicate-candidate} with the existing id); phone and
 * fuzzy name + birth date are reported as possible duplicates for a human to merge (never merged automatically).
 *
 * <p>P3 (e-mail, phone, address, identity document) is encrypted under the candidate's own subject key with blind
 * indexes for the duplicate check ({@link CandidateCipher}). Views carry masked values only; the plain values need
 * {@code rec.candidate.view_sensitive} and each reveal is audited. The expected salary needs
 * {@code rec.compensation.view} (BR-REC-032), otherwise it is null and {@code compensationMasked} is true. The identity
 * document is accepted only once an application reached the offer stage (BR-REC-021, data minimisation).
 */
@Service
public class CandidateService {

    public static final Set<String> SOURCES = Set.of("CAREER_SITE", "INTERNAL_BOARD", "TOPCV", "VIETNAMWORKS",
            "ITVIEC", "LINKEDIN", "FACEBOOK", "EMAIL_INBOX", "AGENCY", "REFERRAL", "MANUAL", "TALENT_POOL", "OTHER");

    /** What a recruiter or the intake may set (null = unchanged on update). */
    public record CandidateInput(String familyName, String middleName, String givenName, String fullName,
            LocalDate birthDate, String genderCode, String nationalityCode, String email, String phone,
            String address, Map<String, Object> profile, List<String> skills, List<String> tags,
            BigDecimal expectedSalaryAmount, String expectedSalaryBasis, Integer noticePeriodDays,
            String sourceChannel) {
    }

    /** A possible duplicate (another candidate) or an employee match (People, C14). */
    public record DuplicateView(String kind, UUID candidateId, String fullName, String status, UUID personId,
            UUID employmentId, String employmentStatus, boolean rehireIneligible, List<String> matchedOn) {
    }

    public record CandidateView(UUID id, String familyName, String middleName, String givenName, String fullName,
            LocalDate birthDate, String genderCode, String nationalityCode, String emailMasked, String phoneMasked,
            boolean hasAddress, String idDocType, String idDocMasked, Map<String, Object> profile, List<String> skills,
            List<String> tags, BigDecimal expectedSalaryAmount, String expectedSalaryBasis, String currencyCode,
            boolean compensationMasked, Integer noticePeriodDays, String sourceChannel, UUID employeePersonId,
            UUID employeeEmploymentId, boolean rehireIneligible, UUID mergedIntoId, String status,
            Instant createdAt, int version) {
    }

    /** The plain P3 values (audited reveal). */
    public record ContactView(UUID candidateId, String email, String phone, String address, String idDocType,
            String idDocNumber) {
    }

    public record SearchHit(UUID id, String fullName, String emailMasked, String phoneMasked, List<String> skills,
            List<String> tags, String sourceChannel, String status, int applicationCount, Instant lastAppliedAt) {
    }

    public record SearchPage(List<SearchHit> items, boolean hasMore) {
    }

    /** Search criteria (all optional, AND-ed); {@code q} matches the name accent-insensitively or an exact e-mail / phone. */
    public record SearchQuery(String q, List<String> skills, List<String> tags, String sourceChannel, String status,
            String nationalityCode, UUID openingId, String stageType, UUID talentPoolId, int limit, int offset) {
    }

    public record CreateResult(CandidateView candidate, List<DuplicateView> possibleDuplicates) {
    }

    private final RecDb db;
    private final CandidateCipher cipher;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final PersonMatchPort people;
    private final JsonMapper json;
    private final HandoffCodes codes;

    public CandidateService(RecDb db, CandidateCipher cipher, AuthorizationService authz, AuditLog audit,
            PersonMatchPort people, JsonMapper json, HandoffCodes codes) {
        this.codes = codes;
        this.db = db;
        this.cipher = cipher;
        this.authz = authz;
        this.audit = audit;
        this.people = people;
        this.json = json;
    }

    // ------------------------------------------------------------------------------------------------ write

    /** A new profile (recruiter or intake); refuses an exact e-mail duplicate. */
    @RecTransactional
    public CreateResult create(CandidateInput in, boolean compensationAllowed) {
        UUID tenant = tenant();
        String fullName = fullName(in);
        if (fullName == null) {
            throw ApiException.unprocessable("name-required", "The candidate's name is required");
        }
        String source = in.sourceChannel() == null ? "MANUAL" : in.sourceChannel();
        requireSource(source);
        String gender = codes.gender("genderCode", in.genderCode()); // PPL-P2C-12: Core's catalogue at entry
        String nationality = codes.nationality("nationalityCode", in.nationalityCode());
        byte[] emailIdx = cipher.emailIndex(tenant, in.email());
        if (emailIdx != null) {
            findActiveByIndex("email_bidx", emailIdx).ifPresent(existing -> {
                throw duplicate(existing);
            });
        }
        if (in.expectedSalaryAmount() != null && !compensationAllowed) {
            throw ApiException.unprocessable("compensation-not-allowed",
                    "Setting the expected salary needs the compensation permission");
        }
        UUID id = Ids.newId();
        Sealed email = cipher.encrypt(tenant, id, "email", CandidateCipher.normaliseEmail(in.email()));
        String phoneN = CandidateCipher.normalisePhone(in.phone());
        Sealed phone = cipher.encrypt(tenant, id, "phone", phoneN);
        Sealed address = cipher.encrypt(tenant, id, "address", in.address());
        int keyVersion = Stream.of(email, phone, address).filter(Objects::nonNull).mapToInt(Sealed::keyVersion)
                .max().orElse(1);
        db.jdbc().sql("""
                insert into rec.candidate (tenant_id, id, family_name, middle_name, given_name, full_name, birth_date,
                       gender_code, nationality_code, email_enc, email_bidx, phone_enc, phone_bidx, phone_last4,
                       address_enc, profile, skills, tags, expected_salary_amount, expected_salary_basis,
                       notice_period_days, source_channel, subject_key_version, created_by, updated_by)
                values (:t, :id, :fam, :mid, :giv, :full, :dob, :gender, :nat, :email, :emailIdx, :phone, :phoneIdx,
                       :last4, :addr, cast(:profile as jsonb), :skills, :tags, :sal, :basis, :notice, :src, :kv, :u, :u)""")
                .param("t", tenant).param("id", id).param("fam", trim(in.familyName()))
                .param("mid", trim(in.middleName())).param("giv", trim(in.givenName())).param("full", fullName)
                .param("dob", in.birthDate()).param("gender", gender)
                .param("nat", nationality).param("email", email == null ? null : email.ciphertext())
                .param("emailIdx", emailIdx).param("phone", phone == null ? null : phone.ciphertext())
                .param("phoneIdx", cipher.blindIndex(tenant, "phone", phoneN))
                .param("last4", CandidateCipher.last4(phoneN))
                .param("addr", address == null ? null : address.ciphertext())
                .param("profile", json.writeValueAsString(in.profile() == null ? Map.of() : in.profile()))
                .param("skills", clean(in.skills())).param("tags", clean(in.tags()))
                .param("sal", in.expectedSalaryAmount()).param("basis", in.expectedSalaryBasis())
                .param("notice", in.noticePeriodDays() == null ? null : in.noticePeriodDays().shortValue())
                .param("src", source).param("kv", keyVersion).param("u", user()).update();
        refreshEmployeeMatch(id);
        return new CreateResult(get(id), duplicatesOf(id, false));
    }

    /** Changes a profile (null fields unchanged; an empty string clears a contact field). */
    @RecTransactional
    public CandidateView update(UUID id, CandidateInput in, int version, boolean compensationAllowed) {
        Row r = row(id);
        if (r.version != version) {
            throw stale();
        }
        if (!"ACTIVE".equals(r.status)) {
            throw ApiException.conflict("candidate-not-active", "The candidate is " + r.status);
        }
        if (in.expectedSalaryAmount() != null && !compensationAllowed) {
            throw ApiException.unprocessable("compensation-not-allowed",
                    "Changing the expected salary needs the compensation permission");
        }
        UUID tenant = tenant();
        Map<String, Object> set = new LinkedHashMap<>();
        if (in.familyName() != null) {
            set.put("family_name", blankToNull(in.familyName()));
        }
        if (in.middleName() != null) {
            set.put("middle_name", blankToNull(in.middleName()));
        }
        if (in.givenName() != null) {
            set.put("given_name", blankToNull(in.givenName()));
        }
        String full = in.fullName() != null ? blankToNull(in.fullName())
                : (in.familyName() != null || in.middleName() != null || in.givenName() != null) ? fullName(in)
                : null;
        if (full != null) {
            set.put("full_name", full);
        }
        if (in.birthDate() != null) {
            set.put("birth_date", in.birthDate());
        }
        if (in.genderCode() != null) {
            set.put("gender_code", codes.gender("genderCode", in.genderCode()));
        }
        if (in.nationalityCode() != null) {
            set.put("nationality_code", codes.nationality("nationalityCode", in.nationalityCode()));
        }
        if (in.email() != null) {
            String n = CandidateCipher.normaliseEmail(in.email());
            byte[] idx = cipher.emailIndex(tenant, n);
            if (idx != null) {
                findActiveByIndex("email_bidx", idx).filter(other -> !other.equals(id)).ifPresent(other -> {
                    throw duplicate(other);
                });
            }
            Sealed s = cipher.encrypt(tenant, id, "email", n);
            set.put("email_enc", s == null ? null : s.ciphertext());
            set.put("email_bidx", idx);
        }
        if (in.phone() != null) {
            String n = CandidateCipher.normalisePhone(in.phone());
            Sealed s = cipher.encrypt(tenant, id, "phone", n);
            set.put("phone_enc", s == null ? null : s.ciphertext());
            set.put("phone_bidx", cipher.blindIndex(tenant, "phone", n));
            set.put("phone_last4", CandidateCipher.last4(n));
        }
        if (in.address() != null) {
            Sealed s = cipher.encrypt(tenant, id, "address", in.address());
            set.put("address_enc", s == null ? null : s.ciphertext());
        }
        if (in.profile() != null) {
            set.put("profile", new JsonValue(json.writeValueAsString(in.profile())));
        }
        if (in.skills() != null) {
            set.put("skills", clean(in.skills()));
        }
        if (in.tags() != null) {
            set.put("tags", clean(in.tags()));
        }
        if (in.expectedSalaryAmount() != null) {
            set.put("expected_salary_amount", in.expectedSalaryAmount());
        }
        if (in.expectedSalaryBasis() != null) {
            set.put("expected_salary_basis", blankToNull(in.expectedSalaryBasis()));
        }
        if (in.noticePeriodDays() != null) {
            set.put("notice_period_days", in.noticePeriodDays().shortValue());
        }
        updateColumns(id, version, set);
        if (in.email() != null || in.phone() != null || in.birthDate() != null || full != null) {
            refreshEmployeeMatch(id);
        }
        return get(id);
    }

    /**
     * Stores the identity document (CCCD / CMND / passport), allowed only once an application of the candidate reached
     * the offer stage (BR-REC-021). An exact match with another active candidate is refused.
     */
    @RecTransactional
    public CandidateView setIdentityDocument(UUID id, String type, String number, int version) {
        Row r = row(id);
        if (r.version != version) {
            throw stale();
        }
        if (!Set.of("CCCD", "CMND", "PASSPORT").contains(type)) {
            throw ApiException.unprocessable("invalid-id-doc-type", "Type must be CCCD, CMND or PASSPORT");
        }
        boolean offerStage = db.jdbc().sql("""
                select exists (select 1 from rec.application a
                                 left join rec.pipeline_stage s on s.id = a.current_stage_id
                                where a.candidate_id = :c
                                  and (a.status in ('OFFERED','READY_TO_HIRE','HIRED')
                                       or s.stage_type in ('OFFER','PREBOARDING','HIRED')))""")
                .param("c", id).query(Boolean.class).single();
        if (!offerStage) {
            throw ApiException.unprocessable("id-doc-before-offer",
                    "Identity documents are collected only from the offer stage (BR-REC-021)");
        }
        UUID tenant = tenant();
        String n = CandidateCipher.normaliseId(number);
        byte[] idx = cipher.idDocIndex(tenant, n);
        findActiveByIndex("id_doc_bidx", idx).filter(other -> !other.equals(id)).ifPresent(other -> {
            throw duplicate(other);
        });
        Sealed s = cipher.encrypt(tenant, id, "id_doc", n);
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("id_doc_type", type);
        set.put("id_doc_enc", s == null ? null : s.ciphertext());
        set.put("id_doc_bidx", idx);
        set.put("id_doc_last4", CandidateCipher.last4(n));
        updateColumns(id, version, set);
        refreshEmployeeMatch(id);
        return get(id);
    }

    // ------------------------------------------------------------------------------------------------ read

    @RecTransactional(readOnly = true)
    public CandidateView get(UUID id) {
        return view(row(id));
    }

    /** True when the candidate exists in the tenant. */
    @RecTransactional(readOnly = true)
    public boolean exists(UUID id) {
        return db.jdbc().sql("select count(*) from rec.candidate where id = :id").param("id", id)
                .query(Integer.class).single() > 0;
    }

    /** The plain contact and identity values; the caller holds view_sensitive. Audited (BR-REC-063). */
    @RecTransactional(readOnly = true)
    public ContactView reveal(UUID id) {
        Row r = row(id);
        if ("ANONYMISED".equals(r.status)) {
            throw ApiException.conflict("candidate-anonymised", "The candidate's data was erased");
        }
        UUID tenant = tenant();
        ContactView v = new ContactView(id, cipher.decrypt(tenant, id, "email", r.emailEnc, r.keyVersion),
                cipher.decrypt(tenant, id, "phone", r.phoneEnc, r.keyVersion),
                cipher.decrypt(tenant, id, "address", r.addressEnc, r.keyVersion), r.idDocType,
                cipher.decrypt(tenant, id, "id_doc", r.idDocEnc, r.keyVersion));
        audit.record(new BusinessAction("READ_SENSITIVE", "rec", "candidate", id, null,
                Map.of("fields", "email,phone,address,id_doc")));
        return v;
    }

    /** The plain e-mail of a candidate for the message gateway (server-side only, never returned to a client). */
    public Optional<String> emailForDelivery(UUID id) {
        Row r = row(id);
        return Optional.ofNullable(cipher.decrypt(tenant(), id, "email", r.emailEnc, r.keyVersion));
    }

    /** The plain phone of a candidate for the message gateway (server-side only). */
    public Optional<String> phoneForDelivery(UUID id) {
        Row r = row(id);
        return Optional.ofNullable(cipher.decrypt(tenant(), id, "phone", r.phoneEnc, r.keyVersion));
    }

    /**
     * Faceted search (BR-REC-025, NFR-REC-008/010): the name accent-insensitively ({@code sys.search_key}, trigram
     * index), or an exact e-mail / phone through the blind index; skills / tags (array overlap, GIN), source, status,
     * nationality, an opening, the current stage type of an application, a talent pool. MERGED / ANONYMISED profiles
     * are left out unless asked for by status.
     */
    @RecTransactional(readOnly = true)
    public SearchPage search(SearchQuery q) {
        UUID tenant = tenant();
        List<String> where = new ArrayList<>();
        Map<String, Object> p = new LinkedHashMap<>();
        if (q.status() == null) {
            where.add("c.status in ('ACTIVE','CLOSED')");
        } else {
            where.add("c.status = :status");
            p.put("status", q.status());
        }
        if (q.q() != null && !q.q().isBlank()) {
            String term = q.q().strip();
            List<String> or = new ArrayList<>();
            or.add("c.full_name_search like '%' || sys.search_key(:q) || '%'");
            p.put("q", term);
            if (term.contains("@")) {
                or.add("c.email_bidx = :qEmail");
                p.put("qEmail", cipher.emailIndex(tenant, term));
            }
            String digits = term.replaceAll("\\D", "");
            if (digits.length() >= 8 && term.matches("^[+\\d\\s.\\-()]+$")) {
                or.add("c.phone_bidx = :qPhone");
                p.put("qPhone", cipher.phoneIndex(tenant, term));
            }
            where.add("(" + String.join(" or ", or) + ")");
        }
        if (q.skills() != null && !q.skills().isEmpty()) {
            where.add("c.skills && cast(:skills as text[])");
            p.put("skills", clean(q.skills()));
        }
        if (q.tags() != null && !q.tags().isEmpty()) {
            where.add("c.tags && cast(:tags as text[])");
            p.put("tags", clean(q.tags()));
        }
        if (q.sourceChannel() != null) {
            where.add("c.source_channel = :src");
            p.put("src", q.sourceChannel());
        }
        if (q.nationalityCode() != null) {
            where.add("c.nationality_code = :nat");
            p.put("nat", q.nationalityCode());
        }
        if (q.openingId() != null || q.stageType() != null) {
            StringBuilder sub = new StringBuilder("""
                    exists (select 1 from rec.application fa left join rec.pipeline_stage fs on fs.id = fa.current_stage_id
                             where fa.candidate_id = c.id""");
            if (q.openingId() != null) {
                sub.append(" and fa.job_opening_id = :opening");
                p.put("opening", q.openingId());
            }
            if (q.stageType() != null) {
                sub.append(" and fs.stage_type = :stageType");
                p.put("stageType", q.stageType());
            }
            where.add(sub.append(")").toString());
        }
        if (q.talentPoolId() != null) {
            where.add("exists (select 1 from rec.talent_pool_member m where m.candidate_id = c.id and m.talent_pool_id = :pool)");
            p.put("pool", q.talentPoolId());
        }
        int limit = Math.clamp(q.limit(), 1, 200);
        p.put("lim", limit + 1);
        p.put("off", Math.max(0, q.offset()));
        List<SearchHit> hits = db.jdbc().sql("""
                select c.id, c.full_name, c.email_enc is not null as has_email, c.phone_last4, c.skills, c.tags,
                       c.source_channel, c.status,
                       (select count(*) from rec.application a where a.candidate_id = c.id) as apps,
                       (select max(a.applied_at) from rec.application a where a.candidate_id = c.id) as last_applied
                  from rec.candidate c
                 where\s""" + String.join(" and ", where) + """
                 order by c.created_at desc, c.id
                 limit :lim offset :off""").params(p)
                .query((rs, n) -> new SearchHit(rs.getObject("id", UUID.class), rs.getString("full_name"),
                        rs.getBoolean("has_email") ? "•••@•••" : null, maskPhone(rs.getString("phone_last4")),
                        strings(rs.getArray("skills")), strings(rs.getArray("tags")), rs.getString("source_channel"),
                        rs.getString("status"), rs.getInt("apps"),
                        Optional.ofNullable(rs.getTimestamp("last_applied")).map(java.sql.Timestamp::toInstant)
                                .orElse(null)))
                .list();
        boolean more = hits.size() > limit;
        return new SearchPage(more ? hits.subList(0, limit) : hits, more);
    }

    /**
     * Possible duplicates of a candidate (BR-REC-023): other active candidates with the same e-mail, phone or identity
     * document (blind index) or a similar name (trigram ≥ 0.6, accent-insensitive) with the same birth date; plus
     * current / former employees from People (C14) when {@code includeEmployees}.
     */
    @RecTransactional(readOnly = true)
    public List<DuplicateView> duplicatesOf(UUID id, boolean includeEmployees) {
        Row r = row(id);
        List<DuplicateView> out = new ArrayList<>(db.jdbc().sql("""
                select o.id, o.full_name, o.status,
                       array_remove(array[
                         case when o.email_bidx = c.email_bidx then 'EMAIL' end,
                         case when o.phone_bidx = c.phone_bidx then 'PHONE' end,
                         case when o.id_doc_bidx = c.id_doc_bidx then 'ID_DOC' end,
                         case when o.birth_date = c.birth_date
                                   and similarity(o.full_name_search, c.full_name_search) >= 0.6 then 'NAME_DOB' end
                       ], null) as matched
                  from rec.candidate c
                  join rec.candidate o on o.id <> c.id and o.status = 'ACTIVE'
                       and (o.email_bidx = c.email_bidx or o.phone_bidx = c.phone_bidx or o.id_doc_bidx = c.id_doc_bidx
                            or (o.birth_date = c.birth_date and o.full_name_search % c.full_name_search))
                 where c.id = :id
                 order by o.created_at""").param("id", id)
                .query((rs, n) -> new DuplicateView("CANDIDATE", rs.getObject("id", UUID.class),
                        rs.getString("full_name"), rs.getString("status"), null, null, null, false,
                        strings(rs.getArray("matched"))))
                .list().stream().filter(d -> !d.matchedOn().isEmpty()).toList());
        if (includeEmployees) {
            employeeMatches(r).forEach(m -> out.add(new DuplicateView("EMPLOYEE", null, null, null, m.personId(),
                    m.employmentId(), m.employmentStatus(), m.rehireIneligible(), m.matchedOn())));
        }
        return out;
    }

    /** Whether People's person match (C14) is wired (false: the stub, the employee check was not run). */
    public boolean employeeMatchAvailable() {
        return people.available();
    }

    // ------------------------------------------------------------------------------------------------ internals

    /** Copies the People match (current / former employee, rehire flag) onto the profile (C14). */
    void refreshEmployeeMatch(UUID id) {
        if (!people.available()) {
            return;
        }
        Row r = row(id);
        List<PersonMatch> matches = employeeMatches(r);
        PersonMatch best = matches.stream().filter(m -> "CURRENT".equals(m.employmentStatus())).findFirst()
                .orElse(matches.isEmpty() ? null : matches.getFirst());
        db.jdbc().sql("""
                update rec.candidate set employee_person_id = :p, employee_employment_id = :e,
                       is_rehire_ineligible = :ri where id = :id""")
                .param("p", best == null ? null : best.personId())
                .param("e", best == null ? null : best.employmentId())
                .param("ri", matches.stream().anyMatch(PersonMatch::rehireIneligible)).param("id", id).update();
    }

    private List<PersonMatch> employeeMatches(Row r) {
        if (!people.available()) {
            return List.of();
        }
        UUID tenant = tenant();
        return people.match(new MatchQuery(cipher.decrypt(tenant, r.id, "email", r.emailEnc, r.keyVersion),
                cipher.decrypt(tenant, r.id, "phone", r.phoneEnc, r.keyVersion),
                cipher.decrypt(tenant, r.id, "id_doc", r.idDocEnc, r.keyVersion), r.fullName, r.birthDate));
    }

    private void updateColumns(UUID id, int version, Map<String, Object> set) {
        StringBuilder sql = new StringBuilder("update rec.candidate set version = version + 1, updated_by = :u");
        Map<String, Object> p = new LinkedHashMap<>();
        for (var e : set.entrySet()) {
            if (e.getValue() instanceof JsonValue j) {
                sql.append(", ").append(e.getKey()).append(" = cast(:").append(e.getKey()).append(" as jsonb)");
                p.put(e.getKey(), j.json());
            } else {
                sql.append(", ").append(e.getKey()).append(" = :").append(e.getKey());
                p.put(e.getKey(), e.getValue());
            }
        }
        sql.append(" where id = :id and version = :v");
        var spec = db.jdbc().sql(sql.toString()).param("u", user()).param("id", id).param("v", version);
        for (var e : p.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        if (spec.update() == 0) {
            throw stale();
        }
    }

    private record JsonValue(String json) {
    }

    private Optional<UUID> findActiveByIndex(String column, byte[] idx) {
        if (idx == null) {
            return Optional.empty();
        }
        return db.jdbc().sql("select id from rec.candidate where " + column + " = :i and status = 'ACTIVE' limit 1")
                .param("i", idx).query(UUID.class).optional();
    }

    /** Finds the active candidate with this e-mail (intake re-uses the profile: one profile per person). */
    public Optional<UUID> findActiveByEmail(String email) {
        return findActiveByIndex("email_bidx", cipher.emailIndex(tenant(), email));
    }

    CandidateView view(Row r) {
        // no user: a job or the candidate portal sending an automatic message (no compensation shown)
        boolean comp = TenantContext.current().userAccountId() != null
                && authz.hasPermission(RecruitmentPermissions.COMPENSATION_VIEW);
        return new CandidateView(r.id, r.familyName, r.middleName, r.givenName, r.fullName, r.birthDate, r.genderCode,
                r.nationalityCode, r.emailEnc == null ? null : "•••@•••", maskPhone(r.phoneLast4),
                r.addressEnc != null, r.idDocType, r.idDocLast4 == null ? null : "••••" + r.idDocLast4, r.profile,
                r.skills, r.tags, comp ? r.expectedSalary : null, comp ? r.expectedBasis : null, r.currency,
                !comp && r.expectedSalary != null, r.noticeDays, r.source, r.employeePersonId,
                r.employeeEmploymentId, r.rehireIneligible, r.mergedInto, r.status, r.createdAt, r.version);
    }

    /** The raw row (no access check; P3 still sealed). */
    Row row(UUID id) {
        return db.jdbc().sql("select * from rec.candidate where id = :id").param("id", id)
                .query((rs, n) -> new Row(rs, json)).optional()
                .orElseThrow(() -> ApiException.notFound("Candidate", id));
    }

    static final class Row {
        final UUID id;
        final String familyName;
        final String middleName;
        final String givenName;
        final String fullName;
        final LocalDate birthDate;
        final String genderCode;
        final String nationalityCode;
        final byte[] emailEnc;
        final byte[] phoneEnc;
        final String phoneLast4;
        final byte[] addressEnc;
        final String idDocType;
        final byte[] idDocEnc;
        final String idDocLast4;
        final Map<String, Object> profile;
        final List<String> skills;
        final List<String> tags;
        final BigDecimal expectedSalary;
        final String expectedBasis;
        final String currency;
        final Integer noticeDays;
        final String source;
        final UUID employeePersonId;
        final UUID employeeEmploymentId;
        final boolean rehireIneligible;
        final UUID mergedInto;
        final int keyVersion;
        final String status;
        final Instant createdAt;
        final int version;

        @SuppressWarnings("unchecked")
        Row(ResultSet rs, JsonMapper json) throws SQLException {
            id = rs.getObject("id", UUID.class);
            familyName = rs.getString("family_name");
            middleName = rs.getString("middle_name");
            givenName = rs.getString("given_name");
            fullName = rs.getString("full_name");
            birthDate = rs.getObject("birth_date", LocalDate.class);
            genderCode = rs.getString("gender_code");
            nationalityCode = rs.getString("nationality_code");
            emailEnc = rs.getBytes("email_enc");
            phoneEnc = rs.getBytes("phone_enc");
            phoneLast4 = rs.getString("phone_last4");
            addressEnc = rs.getBytes("address_enc");
            idDocType = rs.getString("id_doc_type");
            idDocEnc = rs.getBytes("id_doc_enc");
            idDocLast4 = rs.getString("id_doc_last4");
            String p = rs.getString("profile");
            profile = p == null ? Map.of() : json.readValue(p, Map.class);
            skills = strings(rs.getArray("skills"));
            tags = strings(rs.getArray("tags"));
            expectedSalary = rs.getBigDecimal("expected_salary_amount");
            expectedBasis = rs.getString("expected_salary_basis");
            currency = rs.getString("currency_code");
            int nd = rs.getInt("notice_period_days");
            noticeDays = rs.wasNull() ? null : nd;
            source = rs.getString("source_channel");
            employeePersonId = rs.getObject("employee_person_id", UUID.class);
            employeeEmploymentId = rs.getObject("employee_employment_id", UUID.class);
            rehireIneligible = rs.getBoolean("is_rehire_ineligible");
            mergedInto = rs.getObject("merged_into_id", UUID.class);
            keyVersion = rs.getInt("subject_key_version");
            status = rs.getString("status");
            createdAt = rs.getTimestamp("created_at").toInstant();
            version = rs.getInt("version");
        }
    }

    static List<String> strings(Array a) throws SQLException {
        if (a == null) {
            return List.of();
        }
        Object[] arr = (Object[]) a.getArray();
        return Arrays.stream(arr).filter(Objects::nonNull).map(Object::toString).toList();
    }

    static String[] clean(List<String> values) {
        if (values == null) {
            return new String[0];
        }
        return values.stream().filter(Objects::nonNull).map(String::strip).filter(s -> !s.isEmpty()).distinct()
                .limit(100).toArray(String[]::new);
    }

    static String maskPhone(String last4) {
        return last4 == null ? null : "••••" + last4;
    }

    private static String fullName(CandidateInput in) {
        if (in.fullName() != null && !in.fullName().isBlank()) {
            return in.fullName().strip();
        }
        String joined = Stream.of(in.familyName(), in.middleName(), in.givenName()).filter(Objects::nonNull)
                .map(String::strip).filter(s -> !s.isEmpty()).collect(Collectors.joining(" "));
        return joined.isEmpty() ? null : joined;
    }

    public static void requireSource(String source) {
        if (!SOURCES.contains(source)) {
            throw ApiException.unprocessable("invalid-source", "Unknown source channel " + source);
        }
    }

    private static ApiException duplicate(UUID existing) {
        return new ApiException(org.springframework.http.HttpStatus.CONFLICT, "duplicate-candidate",
                "A candidate with the same e-mail or identity document already exists",
                Map.of("candidateId", existing.toString()));
    }

    static ApiException stale() {
        return ApiException.conflict("stale-version", "The record was changed by someone else; reload and retry");
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String blankToNull(String s) {
        return trim(s);
    }

    static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
