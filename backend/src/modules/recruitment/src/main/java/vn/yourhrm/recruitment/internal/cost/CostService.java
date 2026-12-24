package vn.yourhrm.recruitment.internal.cost;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Recruitment cost records (BR-REC-058) in VND per posting / opening / requisition / source channel / org unit.
 * The legal entity and org unit are taken from the requisition (through the opening or posting) when one is named,
 * and drive the data scope. A cost is never deleted: it is voided with a reason. Referral bonus rows are written by
 * the referral qualification only.
 */
@Service
public class CostService {

    static final Set<String> CATEGORIES = Set.of("JOB_BOARD", "AGENCY", "ASSESSMENT", "EVENT", "ADVERTISING",
            "OTHER");

    public record CostCommand(String category, BigDecimal amount, LocalDate incurredOn, UUID requisitionId,
            UUID jobOpeningId, UUID jobPostingId, UUID legalEntityId, UUID orgUnitId, String sourceChannel,
            String vendorName, String description) {
    }

    public record CostView(UUID id, String category, BigDecimal amount, String currencyCode, LocalDate incurredOn,
            UUID legalEntityId, UUID orgUnitId, UUID requisitionId, UUID jobOpeningId, UUID jobPostingId,
            UUID referralId, String sourceChannel, String vendorName, String description, String status,
            String voidReason, Instant createdAt) {
    }

    private final RecDb db;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;

    public CostService(RecDb db, AuthorizationService authz, AuditLog audit, BusinessClock clock) {
        this.db = db;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
    }

    @RecTransactional
    public CostView create(CostCommand c) {
        if (c.category() == null || !CATEGORIES.contains(c.category())) {
            throw ApiException.unprocessable("invalid-cost-category",
                    "Category: " + CATEGORIES + " (referral bonuses come from the referral programme)");
        }
        if (c.amount() == null || c.amount().signum() < 0 || c.incurredOn() == null) {
            throw ApiException.unprocessable("invalid-cost", "An amount >= 0 VND and the date incurred are required");
        }
        UUID requisition = c.requisitionId();
        UUID opening = c.jobOpeningId();
        if (c.jobPostingId() != null) {
            opening = db.jdbc().sql("select job_opening_id from rec.job_posting where tenant_id = :t and id = :id")
                    .param("t", tenant()).param("id", c.jobPostingId()).query(UUID.class).optional()
                    .orElseThrow(() -> ApiException.unprocessable("unknown-posting", "Unknown job posting"));
        }
        if (opening != null) {
            requisition = db.jdbc().sql("select requisition_id from rec.job_opening where tenant_id = :t and id = :id")
                    .param("t", tenant()).param("id", opening).query(UUID.class).optional()
                    .orElseThrow(() -> ApiException.unprocessable("unknown-opening", "Unknown job opening"));
        }
        UUID le = c.legalEntityId();
        UUID ou = c.orgUnitId();
        if (requisition != null) {
            Map<String, Object> q = db.jdbc().sql("""
                            select legal_entity_id, org_unit_id from rec.requisition where tenant_id = :t and id = :id""")
                    .param("t", tenant()).param("id", requisition).query().listOfRows().stream().findFirst()
                    .orElseThrow(() -> ApiException.unprocessable("unknown-requisition", "Unknown requisition"));
            le = (UUID) q.get("legal_entity_id");
            ou = (UUID) q.get("org_unit_id");
        }
        if (le == null && ou == null && requisition == null && blank(c.sourceChannel())) {
            throw ApiException.unprocessable("cost-target-required",
                    "Name a posting, opening, requisition, source channel, org unit or legal entity");
        }
        require(RecruitmentPermissions.COST_UPDATE, ou);
        UUID id = db.jdbc().sql("""
                        insert into rec.recruitment_cost (tenant_id, category, amount, incurred_on, legal_entity_id,
                               org_unit_id, requisition_id, job_opening_id, job_posting_id, source_channel,
                               vendor_name, description, created_by, updated_by)
                        values (:t, :cat, :amt, :d, :le, :ou, :rq, :op, :po, :src, :ven, :desc, :u, :u)
                        returning id""")
                .param("t", tenant()).param("cat", c.category()).param("amt", c.amount()).param("d", c.incurredOn())
                .param("le", le).param("ou", ou).param("rq", requisition).param("op", opening)
                .param("po", c.jobPostingId()).param("src", strip(c.sourceChannel()))
                .param("ven", strip(c.vendorName())).param("desc", strip(c.description())).param("u", user())
                .query(UUID.class).single();
        return get(id);
    }

    @RecTransactional
    public CostView voidCost(UUID id, String reason) {
        CostView c = get(id);
        require(RecruitmentPermissions.COST_UPDATE, c.orgUnitId());
        if (blank(reason)) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        if (!"ACTIVE".equals(c.status())) {
            throw ApiException.conflict("cost-voided", "The cost is already voided");
        }
        if ("REFERRAL_BONUS".equals(c.category())) {
            throw ApiException.conflict("referral-bonus-cost", "A referral bonus follows its referral");
        }
        db.jdbc().sql("""
                        update rec.recruitment_cost set status = 'VOIDED', void_reason = :r, updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).param("r", reason.strip()).param("u", user()).update();
        audit.record(new BusinessAction("VOID", "rec", "recruitment_cost", id, c.legalEntityId(),
                Map.of("reason", reason.strip())));
        return get(id);
    }

    @RecTransactional(readOnly = true)
    public CostView get(UUID id) {
        CostView c = db.jdbc().sql(SELECT + " where tenant_id = :t and id = :id").param("t", tenant())
                .param("id", id).query(CostService::map).optional()
                .orElseThrow(() -> ApiException.notFound("Recruitment cost", id));
        if (!authz.can(RecruitmentPermissions.COST_VIEW, target(c.orgUnitId()))) {
            throw ApiException.notFound("Recruitment cost", id);
        }
        return c;
    }

    @RecTransactional(readOnly = true)
    public List<CostView> list(LocalDate from, LocalDate to, String category) {
        Scope scope = new Scope(authz.scopeFor(RecruitmentPermissions.COST_VIEW, clock.today()));
        if (scope.isEmpty()) {
            return List.of();
        }
        return scope.bind(db.jdbc().sql(SELECT + " where tenant_id = :t and incurred_on >= :f and incurred_on < :to"
                                + " and (cast(:c as text) is null or category = :c) and "
                                + scope.sql("legal_entity_id", "org_unit_id") + " order by incurred_on desc limit 2000"))
                .param("t", tenant()).param("f", from == null ? LocalDate.of(1900, 1, 1) : from)
                .param("to", to == null ? LocalDate.of(9999, 1, 1) : to).param("c", category)
                .query(CostService::map).list();
    }

    private void require(String permission, UUID orgUnit) {
        if (!authz.can(permission, target(orgUnit))) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "out-of-scope",
                    "The cost is outside your data scope");
        }
    }

    private static AuthorizationTarget target(UUID orgUnit) {
        return orgUnit == null ? AuthorizationTarget.tenant() : new AuthorizationTarget.OrgUnit(orgUnit);
    }

    private static final String SELECT = """
            select id, category, amount, currency_code, incurred_on, legal_entity_id, org_unit_id, requisition_id,
                   job_opening_id, job_posting_id, referral_id, source_channel, vendor_name, description, status,
                   void_reason, created_at from rec.recruitment_cost""";

    private static CostView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new CostView(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3), rs.getString(4),
                rs.getObject(5, LocalDate.class), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class),
                rs.getObject(8, UUID.class), rs.getObject(9, UUID.class), rs.getObject(10, UUID.class),
                rs.getObject(11, UUID.class), rs.getString(12), rs.getString(13), rs.getString(14), rs.getString(15),
                rs.getString(16), rs.getTimestamp(17).toInstant());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String strip(String s) {
        return blank(s) ? null : s.strip();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
