package vn.yourhrm.recruitment.internal.pipeline;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.pipeline.PipelineTemplateService.StageView;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * The application lifecycle, owned by the pipeline slice (BR-REC-029/031): the ONLY writer of
 * {@code rec.application.current_stage_id / status} and of {@code rec.stage_history}. Other Recruitment slices (offer,
 * hire hand-off, referral) call it after integration instead of writing those columns themselves.
 *
 * <p>Contract:
 * <ul>
 *   <li>Every method runs in the caller's Recruitment transaction ({@link RecTransactional}, joins it) and locks the
 *       application row ({@code FOR UPDATE}); the change and its {@code stage_history} row commit together.</li>
 *   <li>No authorisation here: the calling service has authorised its own action. {@code actor} is the
 *       {@code core.user_account} id of the human deciding, or null for a system step (People's hand-off result).</li>
 *   <li>Terminal statuses: HIRED, REJECTED, WITHDRAWN, CLOSED. A terminal application cannot move, except
 *       {@link #reopen} (REJECTED / WITHDRAWN / CLOSED, or HIRED after People's {@code HireCancelled}).</li>
 *   <li>Status follows the target stage type: NEW / SCREENING / ASSESSMENT / INTERVIEW → ACTIVE; OFFER → OFFERED;
 *       PREBOARDING → OFFERED (READY_TO_HIRE through {@link #markReadyToHire}); HIRED / REJECTED / WITHDRAWN → same.</li>
 *   <li>REJECTED requires a configured REJECTION reason code and a human {@code decidedBy} (BR-REC-026/029);
 *       WITHDRAWN a WITHDRAWAL reason code.</li>
 *   <li>Errors are {@link ApiException}s: 404 unknown application, 409 {@code application-closed} (terminal), 422
 *       {@code invalid-reason-code}, {@code no-stage-of-type}, {@code decision-maker-required}.</li>
 * </ul>
 */
@Service
public class ApplicationStages {

    public static final Set<String> TERMINAL = Set.of("HIRED", "REJECTED", "WITHDRAWN", "CLOSED");

    /** The result of a move: the new stage and status, and the stage-history row written. */
    public record Moved(UUID applicationId, UUID fromStageId, UUID toStageId, String fromStatus, String toStatus,
            UUID historyId) {
    }

    record Current(UUID id, UUID openingId, UUID stageId, String status) {
    }

    private final RecDb db;
    private final PipelineTemplateService pipelines;
    private final ReasonCodes reasons;

    public ApplicationStages(RecDb db, PipelineTemplateService pipelines, ReasonCodes reasons) {
        this.db = db;
        this.pipelines = pipelines;
        this.reasons = reasons;
    }

    /**
     * Moves the application to a stage of its opening's pipeline (not HIRED / REJECTED / WITHDRAWN: use the dedicated
     * methods). {@code reasonCode} optional (stored as given).
     */
    @RecTransactional
    public Moved moveTo(UUID applicationId, UUID stageId, String reasonCode, UUID actor, boolean bulk) {
        Current c = lock(applicationId);
        requireOpen(c);
        StageView target = pipelines.openingPipeline(c.openingId()).stream().filter(s -> s.id().equals(stageId))
                .findFirst().orElseThrow(() -> ApiException.unprocessable("stage-not-in-pipeline",
                        "The stage is not an active stage of the opening's pipeline"));
        if (Set.of("HIRED", "REJECTED", "WITHDRAWN").contains(target.stageType())) {
            throw ApiException.unprocessable("use-dedicated-action",
                    target.stageType() + " is reached through its own action (reject, withdraw, hand-off)");
        }
        return write(c, target.id(), statusFor(target.stageType(), c.status()), reasonCode, actor, bulk, Map.of());
    }

    /** Moves to the first stage of {@code stageType} of the opening's pipeline (e.g. Dev3: OFFER; Dev4: PREBOARDING). */
    @RecTransactional
    public Moved moveToStageType(UUID applicationId, String stageType, String reasonCode, UUID actor) {
        Current c = lock(applicationId);
        requireOpen(c);
        if (Set.of("HIRED", "REJECTED", "WITHDRAWN").contains(stageType)) {
            throw ApiException.unprocessable("use-dedicated-action", stageType + " has its own action");
        }
        StageView target = pipelines.stageOfType(c.openingId(), stageType);
        return write(c, target.id(), statusFor(stageType, c.status()), reasonCode, actor, false, Map.of());
    }

    /** The application's current status. */
    @RecTransactional(readOnly = true)
    public String status(UUID applicationId) {
        return db.jdbc().sql("select status from rec.application where id = :id").param("id", applicationId)
                .query(String.class).optional().orElseThrow(() -> ApiException.notFound("Application", applicationId));
    }

    /** OFFERED in the OFFER stage (Dev3: offer sent). */
    @RecTransactional
    public Moved markOffered(UUID applicationId, UUID actor) {
        Current c = lock(applicationId);
        requireOpen(c);
        StageView offer = pipelines.stageOfType(c.openingId(), "OFFER");
        return write(c, offer.id(), "OFFERED", null, actor, false, Map.of());
    }

    /** READY_TO_HIRE in the PREBOARDING stage (Dev4: every mandatory pre-boarding item verified, P-REC-09). */
    @RecTransactional
    public Moved markReadyToHire(UUID applicationId, UUID actor) {
        Current c = lock(applicationId);
        requireOpen(c);
        StageView pre = pipelines.stageOfType(c.openingId(), "PREBOARDING");
        return write(c, pre.id(), "READY_TO_HIRE", null, actor, false, Map.of("preboarding_status", "READY"));
    }

    /** HIRED (Dev4: People accepted the hand-off, {@code people.HireHandoffProcessed} ACCEPTED). */
    @RecTransactional
    public Moved markHired(UUID applicationId, Instant hiredAt, UUID actor) {
        Current c = lock(applicationId);
        requireOpen(c);
        StageView hired = pipelines.stageOfType(c.openingId(), "HIRED");
        return write(c, hired.id(), "HIRED", null, actor, false,
                Map.of("hired_at", hiredAt == null ? Instant.now() : hiredAt));
    }

    /**
     * WITHDRAWN at the hire hand-off (Dev4): HR withdrew the hire before the start, or People cancelled it (no-show).
     * Allowed from any open status and from HIRED (the hire is undone, {@code hired_at} cleared). The reason comes
     * from the hand-off ({@code NO_SHOW} or HR's withdrawal reason) and is recorded as given. Empty when the
     * application is already WITHDRAWN (a repeated event).
     */
    @RecTransactional
    public java.util.Optional<Moved> withdrawHire(UUID applicationId, String reasonCode, UUID actor) {
        Current c = lock(applicationId);
        if ("WITHDRAWN".equals(c.status())) {
            return java.util.Optional.empty();
        }
        if (TERMINAL.contains(c.status()) && !"HIRED".equals(c.status())) {
            throw ApiException.conflict("application-closed", "The application is " + c.status());
        }
        StageView withdrawn = pipelines.stageOfType(c.openingId(), "WITHDRAWN");
        Map<String, Object> extra = new java.util.HashMap<>();
        extra.put("withdrawal_reason_code", reasonCode);
        extra.put("hired_at", null);
        return java.util.Optional.of(write(c, withdrawn.id(), "WITHDRAWN", reasonCode, actor, false, extra));
    }

    /** REJECTED with a configured reason, decided by a human (BR-REC-026/029). */
    @RecTransactional
    public Moved reject(UUID applicationId, String reasonCode, UUID decidedBy, boolean bulk) {
        if (decidedBy == null) {
            throw ApiException.unprocessable("decision-maker-required",
                    "A rejection is recorded by a human decision maker (BR-REC-026)");
        }
        reasons.requireValid("REJECTION", reasonCode);
        Current c = lock(applicationId);
        requireOpen(c);
        StageView rejected = pipelines.stageOfType(c.openingId(), "REJECTED");
        return write(c, rejected.id(), "REJECTED", reasonCode, decidedBy, bulk,
                Map.of("rejection_reason_code", reasonCode, "decided_by", decidedBy));
    }

    /** WITHDRAWN by the candidate (recorded by a recruiter, or the candidate portal with actor null). */
    @RecTransactional
    public Moved withdraw(UUID applicationId, String reasonCode, UUID actor, boolean bulk) {
        reasons.requireValid("WITHDRAWAL", reasonCode);
        Current c = lock(applicationId);
        requireOpen(c);
        StageView withdrawn = pipelines.stageOfType(c.openingId(), "WITHDRAWN");
        return write(c, withdrawn.id(), "WITHDRAWN", reasonCode, actor, bulk,
                Map.of("withdrawal_reason_code", reasonCode));
    }

    /** CLOSED without a decision on the candidate (opening cancelled / filled, Dev1). */
    @RecTransactional
    public Moved close(UUID applicationId, String reasonCode, UUID actor) {
        Current c = lock(applicationId);
        requireOpen(c);
        return write(c, c.stageId(), "CLOSED", reasonCode, actor, false, Map.of());
    }

    /**
     * Back to an active stage of {@code stageType} (default SCREENING) from REJECTED / WITHDRAWN / CLOSED, or from
     * HIRED / READY_TO_HIRE after People's {@code HireCancelled} (Dev4, reason e.g. NO_SHOW). Clears the decision.
     */
    @RecTransactional
    public Moved reopen(UUID applicationId, String stageType, String reasonCode, UUID actor) {
        Current c = lock(applicationId);
        String type = stageType == null ? "SCREENING" : stageType;
        if (Set.of("HIRED", "REJECTED", "WITHDRAWN").contains(type)) {
            throw ApiException.unprocessable("use-dedicated-action", type + " has its own action");
        }
        StageView target = pipelines.stageOfType(c.openingId(), type);
        Map<String, Object> clear = new java.util.HashMap<>();
        clear.put("rejection_reason_code", null);
        clear.put("withdrawal_reason_code", null);
        clear.put("decided_by", null);
        clear.put("hired_at", null);
        clear.put("closed_at", null);
        return write(c, target.id(), statusFor(type, "ACTIVE"), reasonCode, actor, false, clear);
    }

    /** ON_HOLD / back to ACTIVE in the same stage. */
    @RecTransactional
    public Moved hold(UUID applicationId, boolean onHold, String reasonCode, UUID actor) {
        Current c = lock(applicationId);
        requireOpen(c);
        String to = onHold ? "ON_HOLD" : "ACTIVE";
        if (to.equals(c.status())) {
            throw ApiException.conflict("no-change", "The application is already " + to);
        }
        return write(c, c.stageId(), to, reasonCode, actor, false, Map.of());
    }

    // ------------------------------------------------------------------------------------------------ internals

    /** The first stage (NEW) and the history row of a new application. Called by the intake in its transaction. */
    Moved start(UUID applicationId, UUID openingId, UUID actor) {
        StageView first = pipelines.stageOfType(openingId, "NEW");
        db.jdbc().sql("update rec.application set current_stage_id = :s where id = :id")
                .param("s", first.id()).param("id", applicationId).update();
        UUID h = history(applicationId, null, first.id(), null, "ACTIVE", null, actor, false);
        return new Moved(applicationId, null, first.id(), null, "ACTIVE", h);
    }

    static String statusFor(String stageType, String current) {
        return switch (stageType) {
            case "OFFER", "PREBOARDING" -> "READY_TO_HIRE".equals(current) ? current : "OFFERED";
            default -> "ACTIVE";
        };
    }

    private Current lock(UUID applicationId) {
        return db.jdbc().sql("""
                select id, job_opening_id, current_stage_id, status from rec.application where id = :id for update""")
                .param("id", applicationId)
                .query((rs, n) -> new Current(rs.getObject("id", UUID.class),
                        rs.getObject("job_opening_id", UUID.class), rs.getObject("current_stage_id", UUID.class),
                        rs.getString("status")))
                .optional().orElseThrow(() -> ApiException.notFound("Application", applicationId));
    }

    private static void requireOpen(Current c) {
        if (TERMINAL.contains(c.status())) {
            throw ApiException.conflict("application-closed", "The application is " + c.status());
        }
    }

    private Moved write(Current c, UUID toStage, String toStatus, String reasonCode, UUID actor, boolean bulk,
            Map<String, Object> extra) {
        if (toStage.equals(c.stageId()) && toStatus.equals(c.status())) {
            throw ApiException.conflict("no-change", "The application is already in this stage");
        }
        StringBuilder set = new StringBuilder("current_stage_id = :s, status = :st, version = version + 1, updated_by = :u");
        boolean terminal = TERMINAL.contains(toStatus);
        set.append(terminal ? ", closed_at = coalesce(closed_at, now())" : "");
        extra.keySet().forEach(k -> set.append(", ").append(k).append(" = :x_").append(k));
        var spec = db.jdbc().sql("update rec.application set " + set + " where id = :id")
                .param("s", toStage).param("st", toStatus).param("u", actor).param("id", c.id());
        for (var e : extra.entrySet()) {
            Object v = e.getValue() instanceof Instant i ? java.sql.Timestamp.from(i) : e.getValue();
            spec = spec.param("x_" + e.getKey(), v);
        }
        spec.update();
        UUID h = history(c.id(), c.stageId(), toStage, c.status(), toStatus, reasonCode, actor, bulk);
        return new Moved(c.id(), c.stageId(), toStage, c.status(), toStatus, h);
    }

    private UUID history(UUID applicationId, UUID from, UUID to, String fromStatus, String toStatus, String reason,
            UUID actor, boolean bulk) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                insert into rec.stage_history (tenant_id, id, application_id, from_stage_id, to_stage_id, from_status,
                       to_status, reason_code, changed_by, is_bulk, created_by)
                values (:t, :id, :a, :f, :to, :fs, :ts, :r, :u, :b, :u)""")
                .param("t", PipelineTemplateService.tenant()).param("id", id).param("a", applicationId)
                .param("f", from).param("to", to).param("fs", fromStatus).param("ts", toStatus).param("r", reason)
                .param("u", actor).param("b", bulk).update();
        return id;
    }
}
