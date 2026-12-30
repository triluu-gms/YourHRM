package vn.yourhrm.recruitment.internal.candidate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.privacy.ConsentChecks;

/**
 * Talent pools (BR-REC-024): named lists of candidates with tags, searchable by skills, tags, nationality and the last
 * stage reached. A candidate is added, listed and used only while the TALENT_POOL consent is valid: every decision asks
 * the SaaS registry ({@link ConsentChecks#hasConsent}, never the cached {@code candidate_consent_ref}); without the
 * registry nobody has consented (fail closed). Members whose consent lapsed are hidden from searches and shown only in
 * the clean-up list ({@code includeLapsed}). Consent references are written by the privacy slice (Dev4).
 */
@Service
public class TalentPoolService {

    public static final String PURPOSE = "TALENT_POOL";
    /** The SaaS registry's code of {@link #PURPOSE} ({@code rec.<purpose lower case>}, RecPersonalDataCatalogue). */
    static final String REGISTRY_PURPOSE = "rec.talent_pool";

    public record PoolView(UUID id, String code, String nameVi, String nameEn, String description, String status,
            int memberCount, int version) {
    }

    public record MemberView(UUID id, UUID candidateId, String fullName, List<String> skills, List<String> candidateTags,
            List<String> tags, String nationalityCode, String lastStageType, Instant addedAt, boolean consentValid) {
    }

    private final RecDb db;
    private final CandidateService candidates;
    private final ObjectProvider<ConsentChecks> consents;

    public TalentPoolService(RecDb db, CandidateService candidates, ObjectProvider<ConsentChecks> consents) {
        this.db = db;
        this.candidates = candidates;
        this.consents = consents;
    }

    /** Valid TALENT_POOL consent of the candidate now (fail closed without the registry). */
    public boolean hasConsent(UUID candidateId) {
        ConsentChecks c = consents.getIfAvailable();
        // the registry's purpose code is rec.talent_pool (CandidateConsents.registryCode), not the local name (P2C fix)
        return c != null && c.hasConsent(CandidateService.tenant(), ConsentChecks.CANDIDATE, candidateId,
                REGISTRY_PURPOSE, Instant.now());
    }

    public void requireConsent(UUID candidateId) {
        if (!hasConsent(candidateId)) {
            throw ApiException.unprocessable("talent-pool-consent-required",
                    "The candidate has no valid talent-pool consent (BR-REC-024)");
        }
    }

    @RecTransactional(readOnly = true)
    public List<PoolView> list() {
        return db.jdbc().sql("""
                select p.*, (select count(*) from rec.talent_pool_member m where m.talent_pool_id = p.id) as members
                  from rec.talent_pool p order by p.status, p.code""").query((rs, n) -> new PoolView(
                rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name_vi"), rs.getString("name_en"),
                rs.getString("description"), rs.getString("status"), rs.getInt("members"), rs.getInt("version")))
                .list();
    }

    @RecTransactional
    public PoolView create(String code, String nameVi, String nameEn, String description) {
        if (code == null || !code.matches("^[A-Z0-9_\\-]{1,40}$")) {
            throw ApiException.unprocessable("invalid-code", "Code must be 1-40 of A-Z, 0-9, _ and -");
        }
        if (!db.jdbc().sql("select 1 from rec.talent_pool where code = :c").param("c", code).query().listOfRows()
                .isEmpty()) {
            throw ApiException.conflict("duplicate-code", "Talent pool " + code + " already exists");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                insert into rec.talent_pool (tenant_id, id, code, name_vi, name_en, description, created_by, updated_by)
                values (:t, :id, :c, :vi, :en, :d, :u, :u)""").param("t", CandidateService.tenant()).param("id", id)
                .param("c", code).param("vi", nameVi).param("en", nameEn).param("d", description)
                .param("u", CandidateService.user()).update();
        return get(id);
    }

    @RecTransactional
    public PoolView update(UUID id, String nameVi, String nameEn, String description, String status, int version) {
        if (status != null && !Set.of("ACTIVE", "INACTIVE").contains(status)) {
            throw ApiException.unprocessable("invalid-status", "Status must be ACTIVE or INACTIVE");
        }
        int n = db.jdbc().sql("""
                update rec.talent_pool set name_vi = coalesce(:vi, name_vi), name_en = coalesce(:en, name_en),
                       description = coalesce(:d, description), status = coalesce(:st, status),
                       version = version + 1, updated_by = :u
                 where id = :id and version = :v""").param("vi", nameVi).param("en", nameEn).param("d", description)
                .param("st", status).param("u", CandidateService.user()).param("id", id).param("v", version).update();
        if (n == 0) {
            get(id);
            throw CandidateService.stale();
        }
        return get(id);
    }

    @RecTransactional(readOnly = true)
    public PoolView get(UUID id) {
        return list().stream().filter(p -> p.id().equals(id)).findFirst()
                .orElseThrow(() -> ApiException.notFound("Talent pool", id));
    }

    /** Adds the candidate (ACTIVE, valid TALENT_POOL consent) to an ACTIVE pool. */
    @RecTransactional
    public MemberView add(UUID poolId, UUID candidateId, List<String> tags) {
        PoolView p = get(poolId);
        if (!"ACTIVE".equals(p.status())) {
            throw ApiException.conflict("pool-inactive", "The talent pool is inactive");
        }
        if (!"ACTIVE".equals(candidates.get(candidateId).status())) {
            throw ApiException.conflict("candidate-not-active", "The candidate is not active");
        }
        requireConsent(candidateId);
        if (!db.jdbc().sql("select 1 from rec.talent_pool_member where talent_pool_id = :p and candidate_id = :c")
                .param("p", poolId).param("c", candidateId).query().listOfRows().isEmpty()) {
            throw ApiException.conflict("already-member", "The candidate is already in this pool");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                insert into rec.talent_pool_member (tenant_id, id, talent_pool_id, candidate_id, tags, added_by,
                       created_by, updated_by)
                values (:t, :id, :p, :c, :tags, :u, :u, :u)""").param("t", CandidateService.tenant()).param("id", id)
                .param("p", poolId).param("c", candidateId).param("tags", CandidateService.clean(tags))
                .param("u", CandidateService.user()).update();
        return members(poolId, null, null, true).stream().filter(m -> m.id().equals(id)).findFirst().orElseThrow();
    }

    @RecTransactional
    public void remove(UUID poolId, UUID candidateId) {
        int n = db.jdbc().sql("delete from rec.talent_pool_member where talent_pool_id = :p and candidate_id = :c")
                .param("p", poolId).param("c", candidateId).update();
        if (n == 0) {
            throw ApiException.notFound("Talent pool member", candidateId);
        }
    }

    /**
     * Members of a pool, filtered by member tags / candidate skills (overlap). Members without valid consent are left
     * out unless {@code includeLapsed} (clean-up list).
     */
    @RecTransactional(readOnly = true)
    public List<MemberView> members(UUID poolId, List<String> tags, List<String> skills, boolean includeLapsed) {
        get(poolId);
        List<String> where = new ArrayList<>(List.of("m.talent_pool_id = :p", "c.status = 'ACTIVE'"));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("p", poolId);
        if (tags != null && !tags.isEmpty()) {
            where.add("(m.tags && cast(:tags as text[]) or c.tags && cast(:tags as text[]))");
            params.put("tags", CandidateService.clean(tags));
        }
        if (skills != null && !skills.isEmpty()) {
            where.add("c.skills && cast(:skills as text[])");
            params.put("skills", CandidateService.clean(skills));
        }
        List<MemberView> rows = db.jdbc().sql("""
                select m.id, m.candidate_id, c.full_name, c.skills, c.tags as ctags, m.tags, c.nationality_code,
                       m.added_at,
                       (select s.stage_type from rec.stage_history h join rec.pipeline_stage s on s.id = h.to_stage_id
                          join rec.application a on a.id = h.application_id
                         where a.candidate_id = c.id and s.stage_type not in ('REJECTED','WITHDRAWN')
                         order by s.seq desc, h.changed_at desc limit 1) as last_stage
                  from rec.talent_pool_member m join rec.candidate c on c.id = m.candidate_id
                 where\s""" + String.join(" and ", where) + " order by m.added_at desc limit 500").params(params)
                .query((rs, n) -> new MemberView(rs.getObject("id", UUID.class),
                        rs.getObject("candidate_id", UUID.class), rs.getString("full_name"),
                        CandidateService.strings(rs.getArray("skills")), CandidateService.strings(rs.getArray("ctags")),
                        CandidateService.strings(rs.getArray("tags")), rs.getString("nationality_code"),
                        rs.getString("last_stage"), rs.getTimestamp("added_at").toInstant(), false))
                .list();
        List<MemberView> out = new ArrayList<>();
        for (MemberView m : rows) {
            boolean ok = hasConsent(m.candidateId());
            if (ok || includeLapsed) {
                out.add(new MemberView(m.id(), m.candidateId(), m.fullName(), m.skills(), m.candidateTags(), m.tags(),
                        m.nationalityCode(), m.lastStageType(), m.addedAt(), ok));
            }
        }
        return out;
    }
}
