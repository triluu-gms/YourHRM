package vn.yourhrm.recruitment.internal.pipeline;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Who sees which applications (BR-REC-032). SQL fragments over the aliases {@code a} (application), {@code o}
 * (job_opening) and {@code r} (requisition):
 * <ul>
 *   <li>{@link #scoped}: recruiters / HR, the permission's Core data scope over the requisition's legal entity, org
 *       unit and work location (BR-REC-011);</li>
 *   <li>{@link #assigned}: hiring managers and interviewers, only openings they are assigned to: member of the
 *       opening's or the requisition's {@code hiring_team} ({@code [{"user_account_id": ...}]}) or panelist of an
 *       interview of the application.</li>
 * </ul>
 */
@Component
public class ApplicationVisibility {

    static final ScopePredicate.Columns COLUMNS = new ScopePredicate.Columns("r.legal_entity_id", "r.org_unit_id",
            "r.work_location_id", null);

    /** The joins every visibility fragment needs (after {@code from rec.application a}). */
    public static final String JOINS = "\n join rec.job_opening o on o.id = a.job_opening_id"
            + "\n join rec.requisition r on r.id = o.requisition_id\n";

    private final AuthorizationService authz;
    private final BusinessClock clock;

    public ApplicationVisibility(AuthorizationService authz, BusinessClock clock) {
        this.authz = authz;
        this.clock = clock;
    }

    /** Applications in the caller's data scope of {@code permission}. */
    public SqlFragment scoped(String permission) {
        return authz.scopeFor(permission, clock.today()).toSql(COLUMNS, "vis");
    }

    /** Applications of the openings the caller is assigned to. */
    public SqlFragment assigned() {
        UUID user = TenantContext.current().userAccountId();
        if (user == null) {
            return new SqlFragment("(false)", Map.of());
        }
        Map<String, Object> p = new HashMap<>();
        p.put("visUser", user.toString());
        p.put("visUserId", user);
        return new SqlFragment("""
                (o.hiring_team @> jsonb_build_array(jsonb_build_object('user_account_id', cast(:visUser as text)))
                 or r.hiring_team @> jsonb_build_array(jsonb_build_object('user_account_id', cast(:visUser as text)))
                 or exists (select 1 from rec.interview vi join rec.interview_panel vp on vp.interview_id = vi.id
                             where vi.application_id = a.id and vp.user_account_id = :visUserId))""", p);
    }

    /** Scoped view or (with the assigned permission) assigned; for a single-record check. */
    public SqlFragment viewable() {
        SqlFragment s = scoped(RecruitmentPermissions.APPLICATION_VIEW);
        if (!authz.hasPermission(RecruitmentPermissions.APPLICATION_VIEW_ASSIGNED)) {
            return s;
        }
        SqlFragment as = assigned();
        Map<String, Object> p = new HashMap<>(s.params());
        p.putAll(as.params());
        return new SqlFragment("(" + s.sql() + " or " + as.sql() + ")", p);
    }

    public boolean compensationVisible() {
        return authz.hasPermission(RecruitmentPermissions.COMPENSATION_VIEW);
    }
}
