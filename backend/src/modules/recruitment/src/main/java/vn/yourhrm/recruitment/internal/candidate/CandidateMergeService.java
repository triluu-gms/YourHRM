package vn.yourhrm.recruitment.internal.candidate;

import java.sql.Array;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.internal.candidate.CandidateCipher.Sealed;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Human-confirmed merge of a duplicate profile into a survivor (BR-REC-023, RK-06): applications, files, messages
 * without an application, and talent-pool memberships move to the survivor; the duplicate becomes MERGED. The merge is
 * recorded in {@code rec.candidate_merge} and audited, and can be reverted within {@value #REVERT_DAYS} days.
 *
 * <p>Refused (409) when the duplicate has a hire hand-off or a HIRED application, or when both applied to the same
 * opening (a recruiter first withdraws / closes one). Consent references stay with the profile they were given for
 * (Dev4 / privacy). Parse proposals are re-encrypted under the survivor's key (the AAD binds them to the candidate).
 * Profile fields are not combined automatically; the recruiter edits the survivor.
 */
@Service
public class CandidateMergeService {

    static final int REVERT_DAYS = 30;

    public record MergeView(UUID id, UUID survivorId, UUID mergedId, List<UUID> movedApplicationIds,
            List<UUID> movedFileIds, List<UUID> movedMessageIds, List<UUID> movedPoolMemberIds,
            List<String> matchReasons, UUID mergedBy, Instant mergedAt, UUID revertedBy, Instant revertedAt) {
    }

    private final RecDb db;
    private final CandidateService candidates;
    private final CandidateCipher cipher;
    private final AuditLog audit;

    public CandidateMergeService(RecDb db, CandidateService candidates, CandidateCipher cipher, AuditLog audit) {
        this.db = db;
        this.candidates = candidates;
        this.cipher = cipher;
        this.audit = audit;
    }

    @RecTransactional
    public MergeView merge(UUID survivorId, UUID mergedId) {
        if (survivorId.equals(mergedId)) {
            throw ApiException.unprocessable("merge-self", "A candidate cannot be merged into itself");
        }
        UUID user = CandidateService.user();
        if (user == null) {
            throw ApiException.unprocessable("decision-maker-required", "A merge is confirmed by a human user");
        }
        lock(survivorId);
        lock(mergedId);
        CandidateService.Row survivor = candidates.row(survivorId);
        CandidateService.Row merged = candidates.row(mergedId);
        if (!"ACTIVE".equals(survivor.status) || !"ACTIVE".equals(merged.status)) {
            throw ApiException.conflict("candidate-not-active", "Both candidates must be ACTIVE");
        }
        if (count("select count(*) from rec.hire_handoff where candidate_id = :m", mergedId) > 0
                || count("select count(*) from rec.application where candidate_id = :m and status = 'HIRED'",
                        mergedId) > 0) {
            throw ApiException.conflict("merge-after-hire", "The duplicate already has a hire; it cannot be merged");
        }
        if (count("""
                select count(*) from rec.application a join rec.application b on b.job_opening_id = a.job_opening_id
                 where a.candidate_id = :m and b.candidate_id = :s""", mergedId, survivorId) > 0) {
            throw ApiException.conflict("conflicting-applications",
                    "Both candidates applied to the same opening; withdraw or close one application first");
        }
        List<String> reasons = candidates.duplicatesOf(survivorId, false).stream()
                .filter(d -> mergedId.equals(d.candidateId())).findFirst().map(d -> d.matchedOn()).orElse(List.of());

        List<UUID> apps = ids("""
                update rec.application set candidate_id = :s, version = version + 1, updated_by = :u
                 where candidate_id = :m returning id""", survivorId, mergedId, user);
        List<UUID> msgs = ids("""
                update rec.candidate_message set candidate_id = :s, updated_by = :u
                 where candidate_id = :m and application_id is null returning id""", survivorId, mergedId, user);
        List<UUID> members = ids("""
                update rec.talent_pool_member p set candidate_id = :s, updated_by = :u
                 where p.candidate_id = :m and not exists (select 1 from rec.talent_pool_member q
                        where q.candidate_id = :s and q.talent_pool_id = p.talent_pool_id) returning id""",
                survivorId, mergedId, user);
        List<UUID> files = moveFiles(mergedId, survivorId, merged.keyVersion, survivor.keyVersion, null);

        db.jdbc().sql("""
                update rec.candidate set status = 'MERGED', merged_into_id = :s, version = version + 1, updated_by = :u
                 where id = :m""").param("s", survivorId).param("u", user).param("m", mergedId).update();
        UUID id = Ids.newId();
        db.jdbc().sql("""
                insert into rec.candidate_merge (tenant_id, id, survivor_id, merged_id, moved_application_ids,
                       moved_file_ids, moved_message_ids, moved_pool_member_ids, match_reasons, merged_by, created_by,
                       updated_by)
                values (:t, :id, :s, :m, :apps, :files, :msgs, :members, :reasons, :u, :u, :u)""")
                .param("t", CandidateService.tenant()).param("id", id).param("s", survivorId).param("m", mergedId)
                .param("apps", apps.toArray(UUID[]::new)).param("files", files.toArray(UUID[]::new))
                .param("msgs", msgs.toArray(UUID[]::new)).param("members", members.toArray(UUID[]::new))
                .param("reasons", reasons.toArray(String[]::new)).param("u", user).update();
        audit.record(new BusinessAction("MERGE", "rec", "candidate", survivorId, null,
                Map.of("mergedId", mergedId.toString(), "mergeId", id.toString(),
                        "applications", Integer.toString(apps.size()), "matchedOn", String.join(",", reasons))));
        return get(id);
    }

    /** Reverts a merge within 30 days: the moved records go back and the duplicate is ACTIVE again. */
    @RecTransactional
    public MergeView revert(UUID mergeId) {
        MergeView m = get(mergeId);
        if (m.revertedAt() != null) {
            throw ApiException.conflict("already-reverted", "The merge was already reverted");
        }
        if (m.mergedAt().plus(Duration.ofDays(REVERT_DAYS)).isBefore(Instant.now())) {
            throw ApiException.conflict("revert-window-over", "A merge can be reverted within " + REVERT_DAYS + " days");
        }
        UUID user = CandidateService.user();
        lock(m.survivorId());
        lock(m.mergedId());
        CandidateService.Row survivor = candidates.row(m.survivorId());
        CandidateService.Row merged = candidates.row(m.mergedId());
        if (!m.movedApplicationIds().isEmpty()) {
            db.jdbc().sql("""
                    update rec.application set candidate_id = :m, version = version + 1, updated_by = :u
                     where id in (:ids) and candidate_id = :s""").param("m", m.mergedId()).param("u", user)
                    .param("ids", m.movedApplicationIds()).param("s", m.survivorId()).update();
        }
        if (!m.movedMessageIds().isEmpty()) {
            db.jdbc().sql("update rec.candidate_message set candidate_id = :m where id in (:ids) and candidate_id = :s")
                    .param("m", m.mergedId()).param("ids", m.movedMessageIds()).param("s", m.survivorId()).update();
        }
        if (!m.movedPoolMemberIds().isEmpty()) {
            db.jdbc().sql("update rec.talent_pool_member set candidate_id = :m where id in (:ids) and candidate_id = :s")
                    .param("m", m.mergedId()).param("ids", m.movedPoolMemberIds()).param("s", m.survivorId())
                    .update();
        }
        if (!m.movedFileIds().isEmpty()) {
            moveFiles(m.survivorId(), m.mergedId(), survivor.keyVersion, merged.keyVersion, m.movedFileIds());
        }
        db.jdbc().sql("""
                update rec.candidate set status = 'ACTIVE', merged_into_id = null, version = version + 1, updated_by = :u
                 where id = :m""").param("u", user).param("m", m.mergedId()).update();
        db.jdbc().sql("""
                update rec.candidate_merge set reverted_at = now(), reverted_by = :u, version = version + 1, updated_by = :u
                 where id = :id""").param("u", user).param("id", mergeId).update();
        audit.record(new BusinessAction("UNMERGE", "rec", "candidate", m.survivorId(), null,
                Map.of("mergedId", m.mergedId().toString(), "mergeId", mergeId.toString())));
        return get(mergeId);
    }

    @RecTransactional(readOnly = true)
    public List<MergeView> ofCandidate(UUID candidateId) {
        return db.jdbc().sql("""
                select * from rec.candidate_merge where survivor_id = :c or merged_id = :c order by merged_at desc""")
                .param("c", candidateId).query((rs, n) -> view(rs)).list();
    }

    @RecTransactional(readOnly = true)
    public MergeView get(UUID id) {
        return db.jdbc().sql("select * from rec.candidate_merge where id = :id").param("id", id)
                .query((rs, n) -> view(rs)).optional().orElseThrow(() -> ApiException.notFound("Merge", id));
    }

    /** Moves files (all of {@code from}, or {@code only}) re-encrypting the parse proposal under the target's key. */
    private List<UUID> moveFiles(UUID from, UUID to, int fromKeyVersion, int toKeyVersion, List<UUID> only) {
        UUID tenant = CandidateService.tenant();
        List<UUID> moved = new ArrayList<>();
        var rows = db.jdbc().sql("select id, parsed_enc from rec.candidate_file where candidate_id = :c")
                .param("c", from).query().listOfRows();
        for (var r : rows) {
            UUID fid = (UUID) r.get("id");
            if (only != null && !only.contains(fid)) {
                continue;
            }
            byte[] enc = (byte[]) r.get("parsed_enc");
            byte[] re = null;
            if (enc != null) {
                String plain = cipher.decrypt(tenant, from, "parsed", enc, fromKeyVersion);
                Sealed s = cipher.encrypt(tenant, to, "parsed", plain);
                re = s == null ? null : s.ciphertext();
            }
            db.jdbc().sql("""
                    update rec.candidate_file set candidate_id = :to, parsed_enc = :enc, version = version + 1
                     where id = :id""").param("to", to).param("enc", re).param("id", fid).update();
            moved.add(fid);
        }
        return moved;
    }

    private void lock(UUID candidateId) {
        if (db.jdbc().sql("select id from rec.candidate where id = :id for update").param("id", candidateId)
                .query(UUID.class).optional().isEmpty()) {
            throw ApiException.notFound("Candidate", candidateId);
        }
    }

    private int count(String sql, UUID m) {
        return db.jdbc().sql(sql).param("m", m).query(Integer.class).single();
    }

    private int count(String sql, UUID m, UUID s) {
        return db.jdbc().sql(sql).param("m", m).param("s", s).query(Integer.class).single();
    }

    private List<UUID> ids(String sql, UUID s, UUID m, UUID u) {
        return db.jdbc().sql(sql).param("s", s).param("m", m).param("u", u).query(UUID.class).list();
    }

    private static MergeView view(java.sql.ResultSet rs) throws SQLException {
        Instant reverted = rs.getTimestamp("reverted_at") == null ? null : rs.getTimestamp("reverted_at").toInstant();
        return new MergeView(rs.getObject("id", UUID.class), rs.getObject("survivor_id", UUID.class),
                rs.getObject("merged_id", UUID.class), uuids(rs.getArray("moved_application_ids")),
                uuids(rs.getArray("moved_file_ids")), uuids(rs.getArray("moved_message_ids")),
                uuids(rs.getArray("moved_pool_member_ids")), CandidateService.strings(rs.getArray("match_reasons")),
                rs.getObject("merged_by", UUID.class), rs.getTimestamp("merged_at").toInstant(),
                rs.getObject("reverted_by", UUID.class), reverted);
    }

    private static List<UUID> uuids(Array a) throws SQLException {
        if (a == null) {
            return List.of();
        }
        List<UUID> out = new ArrayList<>();
        for (Object o : (Object[]) a.getArray()) {
            out.add(o instanceof UUID u ? u : UUID.fromString(o.toString()));
        }
        return out;
    }
}
