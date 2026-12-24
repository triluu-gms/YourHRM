package vn.yourhrm.attendance.internal.application.signoff;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.internal.application.notify.Dev4R2Notifications;
import vn.yourhrm.attendance.internal.application.timesheet.TimesheetRecomputedSink;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore.ConfirmedAnswer;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore.SignedUnit;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;

/**
 * Dev4 ta-p2-r2: a confirmation (BR-ATT-077) or a sign-off (BR-ATT-078) is evidence of the figures it was given on.
 * When daily processing rewrites days of an OPEN / IN_REVIEW period and the totals change:
 * <ul>
 *   <li>D-ta-dev4-08: the employee's CONFIRMED answer becomes RECONFIRM_REQUIRED and the employee is told (the totals
 *       compared are days, day value, worked / night / absent hours, late / early / OT candidate minutes and the
 *       quantity per code of the employee's days in the period);</li>
 *   <li>D-ta-dev4-09: a SIGNED sign-off of an org unit where the employee has days is revoked by the system (reason
 *       {@value #AUTO_REVOKE_REASON}, audit {@code AUTO_REVOKE_SIGN_OFF}), the signer is told, and the unit counts in
 *       SIGNOFF_MISSING again until it is signed anew.</li>
 * </ul>
 * A recalculation that leaves the totals as they were (a new rule version, the same figures) changes nothing.
 * Answers and sign-offs given before this change have no stored totals and are left alone.
 * <p>Dev4 ta-p2-r3 (D-ta-r2-dev4-03): a DISPUTED answer whose dispute filed correction requests becomes
 * RECONFIRM_REQUIRED (the employee is told) once none of those requests is PENDING any more and the employee's totals
 * differ from those disputed on: checked after each recalculation and after each correction outcome (a rejection
 * recomputes nothing but may be the last request decided). A comment-only dispute is closed by HR instead
 * (D-ta-r2-dev4-02) and is not turned into a new confirmation.
 */
@Service
public class TimesheetFigureWatcher implements TimesheetRecomputedSink,
        vn.yourhrm.attendance.internal.application.timesheet.CorrectionDecidedSink {

    static final String AUTO_REVOKE_REASON = "Bảng công được tính lại làm thay đổi số liệu sau khi ký / "
            + "Timesheet figures changed by a recalculation after the sign-off";
    private static final Logger log = LoggerFactory.getLogger(TimesheetFigureWatcher.class);

    private final SignoffStore store;
    private final Dev4R2Notifications notices;
    private final AuditLog audit;

    TimesheetFigureWatcher(SignoffStore store, Dev4R2Notifications notices, AuditLog audit) {
        this.store = store;
        this.notices = notices;
        this.audit = audit;
    }

    @Override
    @AttTransactional
    public void recomputed(UUID employmentId, LocalDate from, LocalDate to) {
        for (ConfirmedAnswer a : store.confirmedAnswers(employmentId, from, to)) {
            String now = store.summaries(a.periodId(), a.legalEntityId(), a.periodStart(), a.periodEnd(),
                    employmentId, null).getOrDefault(employmentId, null);
            if (now != null && store.summaryEquals(a.id(), now)) {
                continue;
            }
            if (store.requireReconfirmation(a.id())) {
                log.info("Timesheet confirmation {} needs a new confirmation: figures changed", a.id());
                notices.reconfirmRequired(a.id(), employmentId, a.periodStart(), a.periodEnd());
            }
        }
        settleDisputes(employmentId, from, to); // Dev4 ta-p2-r3 (D-ta-r2-dev4-03)
        for (SignedUnit s : store.signedUnitsOf(employmentId, from, to)) {
            String now = unitHash(store, s.periodId(), s.legalEntityId(), s.orgUnitId(), s.periodStart(),
                    s.periodEnd());
            if (now.equals(store.signoffHash(s.id()))) {
                continue;
            }
            if (store.autoRevoke(s.id(), AUTO_REVOKE_REASON)) {
                audit.record(new BusinessAction("AUTO_REVOKE_SIGN_OFF", "att", "timesheet_signoff", s.id(),
                        s.legalEntityId(), Map.of("periodId", s.periodId().toString(), "orgUnitId",
                                s.orgUnitId().toString(), "trigger", "RECALCULATION",
                                "employmentId", employmentId.toString())));
                notices.signoffRevoked(s.id(), s.periodId(), s.signedBy(), s.periodStart(), s.periodEnd());
            }
        }
    }

    // Dev4 ta-p2-r3 (D-ta-r2-dev4-03) --------------------------------------------------------------------------

    @Override
    @AttTransactional
    public void correctionDecided(UUID correctionId) {
        store.correctionDay(correctionId).ifPresent(d -> settleDisputes(d.getKey(), d.getValue(), d.getValue()));
    }

    private void settleDisputes(UUID employmentId, LocalDate from, LocalDate to) {
        for (ConfirmedAnswer a : store.settledDisputes(employmentId, from, to)) {
            String now = store.summaries(a.periodId(), a.legalEntityId(), a.periodStart(), a.periodEnd(),
                    employmentId, null).getOrDefault(employmentId, null);
            if (now != null && store.summaryEquals(a.id(), now)) {
                continue;
            }
            if (store.requireReconfirmationOfDispute(a.id())) {
                log.info("Timesheet dispute {} settled with changed figures: a new confirmation is needed", a.id());
                notices.disputeSettled(a.id(), employmentId, a.periodStart(), a.periodEnd());
            }
        }
    }
    // end Dev4 ta-p2-r3

    /** md5 of the unit's per-employee totals in the period (order: employment id). */
    static String unitHash(SignoffStore store, UUID periodId, UUID legalEntityId, UUID orgUnitId, LocalDate from,
            LocalDate to) {
        Map<UUID, String> all = store.summaries(periodId, legalEntityId, from, to, null, orgUnitId);
        StringBuilder b = new StringBuilder();
        all.forEach((e, s) -> b.append(e).append('=').append(s).append('\n'));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5")
                    .digest(b.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
