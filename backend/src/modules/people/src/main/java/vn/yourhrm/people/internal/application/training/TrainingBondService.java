package vn.yourhrm.people.internal.application.training;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.TrainingRefundCancelled;
import vn.yourhrm.people.api.TrainingRefundRequested;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.people.internal.application.training.TrainingService.EnrolmentView;
import vn.yourhrm.people.internal.application.training.TrainingService.SessionView;
import vn.yourhrm.people.internal.domain.training.TrainingRules;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Training commitments / training contracts (BR-PPL-101, Labour Code Art. 61-62 [verify-legal], C20): the cost the
 * employer pays and the period the employee commits to work afterwards. DRAFT → ACTIVE once signed.
 * <ul>
 *   <li>When a termination is scheduled before the commitment end, the refund is computed
 *       ({@link TrainingRules#refund}). Employee-initiated leave and dismissal → REFUND_REQUESTED with
 *       {@code people.TrainingRefundRequested} to the final settlement; any other ground (employer-initiated,
 *       mutual, contract expiry ...) → REFUND_REVIEW, where HR requests or waives the refund.</li>
 *   <li>A cancelled termination reverts the bond to ACTIVE ({@code people.TrainingRefundCancelled} if requested).</li>
 *   <li>HR may waive a refund with a reason.</li>
 * </ul>
 */
@Service
public class TrainingBondService {

    public record BondInput(UUID employmentId, UUID sessionId, UUID enrolmentId, String title,
            BigDecimal trainingCostAmount, String currencyCode, Integer commitmentMonths, LocalDate commitmentStart,
            String refundMethod) {
    }

    public record BondView(UUID id, UUID personId, UUID employmentId, String employeeNo, String employeeName,
            UUID legalEntityId, UUID sessionId, UUID enrolmentId, String title, BigDecimal trainingCostAmount,
            String currencyCode, int commitmentMonths, LocalDate commitmentStart, LocalDate commitmentEnd,
            String refundMethod, LocalDate signedDate, UUID documentId, String status, boolean served,
            UUID separationId, LocalDate terminationDate, BigDecimal refundAmount, Instant refundRequestedAt,
            String waiverReason, int version) {
    }

    static final String SELECT = """
            select b.*, e.employee_no, e.legal_entity_id, p.full_name
              from hr.training_bond b
              join hr.employment e on e.tenant_id = b.tenant_id and e.id = b.employment_id
              join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
            """;

    private final HrDb db;
    private final HrOutbox outbox;
    private final EmployeeAccess access;
    private final SelfServiceScope self;
    private final TrainingService training;
    private final BusinessClock clock;

    public TrainingBondService(HrDb db, HrOutbox outbox, EmployeeAccess access, SelfServiceScope self,
            TrainingService training, BusinessClock clock) {
        this.db = db;
        this.outbox = outbox;
        this.access = access;
        this.self = self;
        this.training = training;
        this.clock = clock;
    }

    // ================================================================================================ reads

    @HrTransactional(readOnly = true)
    public List<BondView> list(String status) {
        LocalDate today = clock.today();
        var scope = access.scope(PeoplePermissions.TRAINING_VIEW, today, "s");
        return db.jdbc().sql(SELECT + """
                          left join lateral (select x.org_unit_id, x.location_id from hr.assignment x
                                where x.tenant_id = e.tenant_id and x.employment_id = e.id
                                  and x.assignment_type = 'PRIMARY' and x.superseded_at is null
                                order by (x.valid_during @> cast(:asOf as date)) desc, x.valid_from desc limit 1) pa on true
                         where b.tenant_id = :t and (cast(:st as text) is null or b.status = :st)
                           and""" + " " + scope.sql() + " order by b.commitment_end desc")
                .param("t", tenant()).param("st", status).param("asOf", today).params(scope.params())
                .query((rs, n) -> bond(rs)).list();
    }

    @HrTransactional(readOnly = true)
    public BondView get(UUID id) {
        BondView b = bond(id);
        access.require(PeoplePermissions.TRAINING_VIEW, b.employmentId(), clock.today());
        return b;
    }

    @HrTransactional(readOnly = true)
    public List<BondView> mine() {
        List<UUID> mine = self.require(PeoplePermissions.ESS_VIEW).employmentIds();
        return db.jdbc().sql(SELECT + " where b.tenant_id = :t and b.employment_id in (:e) and b.status <> 'CANCELLED'"
                        + " order by b.commitment_start desc")
                .param("t", tenant()).param("e", mine).query((rs, n) -> bond(rs)).list();
    }

    // ================================================================================================ lifecycle

    /**
     * Records a commitment (DRAFT). From an enrolment the defaults are its class: title, cost per participant and a
     * commitment starting the day after the class ends.
     */
    @HrTransactional
    public BondView create(BondInput in) {
        UUID employment = in.employmentId();
        UUID session = in.sessionId();
        String title = TrainingService.trim(in.title());
        BigDecimal cost = in.trainingCostAmount();
        LocalDate start = in.commitmentStart();
        String currency = in.currencyCode();
        if (in.enrolmentId() != null) {
            EnrolmentView x = training.enrolment(in.enrolmentId());
            if (employment != null && !employment.equals(x.employmentId())) {
                throw ApiException.unprocessable("invalid-enrolment", "The enrolment belongs to another employee");
            }
            employment = x.employmentId();
            session = x.sessionId();
        }
        if (session != null) {
            SessionView s = training.session(session);
            title = title == null ? s.title() : title;
            cost = cost == null ? training.perHead(s) : cost;
            start = start == null ? s.endDate().plusDays(1) : start;
            currency = currency == null ? s.currencyCode() : currency;
        }
        if (employment == null) {
            throw ApiException.unprocessable("employment-required", "Name the employee");
        }
        access.require(PeoplePermissions.TRAINING_BOND_UPDATE, employment, clock.today());
        if (title == null || cost == null || cost.signum() <= 0 || start == null) {
            throw ApiException.unprocessable("required", "Title, a positive training cost and the commitment start "
                    + "are required");
        }
        if (in.commitmentMonths() == null || in.commitmentMonths() <= 0) {
            throw ApiException.unprocessable("invalid-commitment", "The commitment is a positive number of months");
        }
        String method = in.refundMethod() == null ? "PRO_RATA" : in.refundMethod().toUpperCase(Locale.ROOT);
        if (!List.of("PRO_RATA", "FULL").contains(method)) {
            throw ApiException.unprocessable("invalid-refund-method", "PRO_RATA or FULL");
        }
        currency = TrainingService.currency(currency);
        UUID person = db.jdbc().sql("select person_id from hr.employment where tenant_id = :t and id = :e")
                .param("t", tenant()).param("e", employment).query(UUID.class).single();
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.training_bond (tenant_id, id, person_id, employment_id, session_id,
                               enrolment_id, title, training_cost_amount, currency_code, commitment_months,
                               commitment_start, commitment_end, refund_method, created_by)
                        values (:t, :id, :p, :e, :s, :x, :title, :cost, :cur, :m, :start, :end, :method, :actor)""")
                .param("t", tenant()).param("id", id).param("p", person).param("e", employment).param("s", session)
                .param("x", in.enrolmentId()).param("title", title)
                .param("cost", cost.setScale(TrainingRules.minorUnits(currency), java.math.RoundingMode.HALF_UP))
                .param("cur", currency).param("m", in.commitmentMonths()).param("start", start)
                .param("end", TrainingRules.commitmentEnd(start, in.commitmentMonths())).param("method", method)
                .param("actor", actor()).update();
        return bond(id);
    }

    /** The signed training contract: DRAFT → ACTIVE. */
    @HrTransactional
    public BondView sign(UUID id, LocalDate signedDate, UUID documentId, Integer version) {
        BondView b = require(id, version);
        if (!"DRAFT".equals(b.status())) {
            throw ApiException.conflict("invalid-status-transition", "Only a draft commitment is signed");
        }
        if (signedDate == null || signedDate.isAfter(clock.today())) {
            throw ApiException.unprocessable("invalid-signed-date", "The signing date is required, not in the future");
        }
        update(id, "status = 'ACTIVE', signed_date = :d, document_id = :doc", signedDate, documentId);
        return bond(id);
    }

    @HrTransactional
    public BondView cancel(UUID id, Integer version) {
        BondView b = require(id, version);
        if (!List.of("DRAFT", "ACTIVE").contains(b.status())) {
            throw ApiException.conflict("invalid-status-transition", "A " + b.status() + " commitment is not cancelled");
        }
        update(id, "status = 'CANCELLED'", null, null);
        return bond(id);
    }

    /** HR confirms the refund of a bond under review. */
    @HrTransactional
    public BondView requestRefund(UUID id, Integer version) {
        BondView b = require(id, version);
        if (!"REFUND_REVIEW".equals(b.status())) {
            throw ApiException.conflict("invalid-status-transition", "Only a refund under review can be requested");
        }
        requestRefund(b);
        return bond(id);
    }

    /** HR waives the refund (under review or already requested; the latter cancels it in the settlement). */
    @HrTransactional
    public BondView waive(UUID id, String reason, Integer version) {
        BondView b = require(id, version);
        if (!List.of("REFUND_REVIEW", "REFUND_REQUESTED").contains(b.status())) {
            throw ApiException.conflict("invalid-status-transition", "Only an owed refund can be waived");
        }
        if (TrainingService.trim(reason) == null) {
            throw ApiException.unprocessable("waiver-reason-required", "Give the reason of the waiver");
        }
        db.jdbc().sql("""
                        update hr.training_bond set status = 'WAIVED', waiver_reason = :r, updated_by = :actor,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("r", TrainingService.trim(reason)).param("actor", actor()).param("t", tenant()).param("id", id)
                .update();
        if ("REFUND_REQUESTED".equals(b.status())) {
            outbox.publish(new TrainingRefundCancelled(tenant(), b.legalEntityId(), b.personId(), b.employmentId(),
                    b.terminationDate(), b.id(), b.separationId(), "WAIVED"));
        }
        return bond(id);
    }

    // ================================================================================================ separation

    /**
     * A termination was scheduled (in the separation transaction): every ACTIVE commitment of the employment not
     * served by the termination date owes a refund.
     */
    void onTerminationScheduled(UUID employmentId, UUID separationId, LocalDate terminationDate, String initiatedBy,
            String separationType) {
        boolean automatic = "EMPLOYEE".equals(initiatedBy) || "DISMISSAL".equals(separationType);
        for (BondView b : db.jdbc().sql(SELECT + """
                         where b.tenant_id = :t and b.employment_id = :e and b.status = 'ACTIVE'""")
                .param("t", tenant()).param("e", employmentId).query((rs, n) -> bond(rs)).list()) {
            if (!terminationDate.isBefore(b.commitmentEnd())) {
                continue;
            }
            BigDecimal refund = TrainingRules.refund(b.trainingCostAmount(), b.currencyCode(), b.commitmentStart(),
                    b.commitmentEnd(), terminationDate, b.refundMethod());
            db.jdbc().sql("""
                            update hr.training_bond set status = 'REFUND_REVIEW', separation_id = :s,
                                   termination_date = :d, refund_amount = :r, updated_by = :actor,
                                   version = version + 1 where tenant_id = :t and id = :id""")
                    .param("s", separationId).param("d", terminationDate).param("r", refund).param("actor", actor())
                    .param("t", tenant()).param("id", b.id()).update();
            if (automatic) {
                requestRefund(bond(b.id()));
            }
        }
    }

    /** The termination was cancelled: owed refunds of that separation revert to ACTIVE. */
    void onTerminationCancelled(UUID separationId) {
        for (BondView b : db.jdbc().sql(SELECT + """
                         where b.tenant_id = :t and b.separation_id = :s
                           and b.status in ('REFUND_REVIEW','REFUND_REQUESTED')""")
                .param("t", tenant()).param("s", separationId).query((rs, n) -> bond(rs)).list()) {
            db.jdbc().sql("""
                            update hr.training_bond set status = 'ACTIVE', separation_id = null,
                                   termination_date = null, refund_amount = null, refund_requested_at = null,
                                   updated_by = :actor, version = version + 1 where tenant_id = :t and id = :id""")
                    .param("actor", actor()).param("t", tenant()).param("id", b.id()).update();
            if ("REFUND_REQUESTED".equals(b.status())) {
                outbox.publish(new TrainingRefundCancelled(tenant(), b.legalEntityId(), b.personId(),
                        b.employmentId(), b.terminationDate(), b.id(), separationId, "TERMINATION_CANCELLED"));
            }
        }
    }

    private void requestRefund(BondView b) {
        db.jdbc().sql("""
                        update hr.training_bond set status = 'REFUND_REQUESTED', refund_requested_at = now(),
                               updated_by = :actor, version = version + 1 where tenant_id = :t and id = :id""")
                .param("actor", actor()).param("t", tenant()).param("id", b.id()).update();
        // PAY-P2C-08 (decision-log §21, IF-PAY-C-08): Payroll consumes people.TrainingRefundRequested /
        // TrainingRefundCancelled (PeopleEventListener) and opens / cancels an OTHER deduction order from the
        // termination month, recovered in the final settlement without the 30% cap; what is not recovered is left to
        // C&B. Deducting training costs from the final pay (Labour Code art. 62) is [verify-legal].
        outbox.publish(new TrainingRefundRequested(tenant(), b.legalEntityId(), b.personId(), b.employmentId(),
                b.terminationDate(), b.id(), b.separationId(), b.refundAmount(), b.currencyCode(), b.refundMethod(),
                b.commitmentStart(), b.commitmentEnd()));
    }

    // ================================================================================================ helpers

    private BondView require(UUID id, Integer version) {
        BondView b = bond(id);
        access.require(PeoplePermissions.TRAINING_BOND_UPDATE, b.employmentId(), clock.today());
        if (version == null || version != b.version()) {
            throw TrainingService.stale();
        }
        return b;
    }

    private void update(UUID id, String set, LocalDate d, UUID doc) {
        db.jdbc().sql("update hr.training_bond set " + set
                        + ", updated_by = :actor, version = version + 1 where tenant_id = :t and id = :id")
                .param("d", d).param("doc", doc).param("actor", actor()).param("t", tenant()).param("id", id)
                .update();
    }

    BondView bond(UUID id) {
        return db.jdbc().sql(SELECT + " where b.tenant_id = :t and b.id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> bond(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Training commitment", id));
    }

    private BondView bond(ResultSet rs) throws SQLException {
        LocalDate end = rs.getObject("commitment_end", LocalDate.class);
        String status = rs.getString("status");
        return new BondView(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getString("employee_no"), rs.getString("full_name"),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("session_id", UUID.class),
                rs.getObject("enrolment_id", UUID.class), rs.getString("title"),
                rs.getBigDecimal("training_cost_amount"), rs.getString("currency_code"),
                rs.getInt("commitment_months"), rs.getObject("commitment_start", LocalDate.class), end,
                rs.getString("refund_method"), rs.getObject("signed_date", LocalDate.class),
                rs.getObject("document_id", UUID.class), status,
                "ACTIVE".equals(status) && end.isBefore(clock.today()),
                rs.getObject("separation_id", UUID.class), rs.getObject("termination_date", LocalDate.class),
                rs.getBigDecimal("refund_amount"), TrainingService.instant(rs, "refund_requested_at"),
                rs.getString("waiver_reason"), rs.getInt("version"));
    }

    private static UUID tenant() {
        return TrainingService.tenant();
    }

    private static UUID actor() {
        return TrainingService.actor();
    }
}
