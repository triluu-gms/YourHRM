package vn.yourhrm.people.internal.application.appraisal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Read access to appraisals, the KPI library and the cycle goals (decision PPL-P2C-05): any one of
 * {@code hr.appraisal.view / update / review / calibrate}, each within its own data scope (the union of the scopes).
 * {@code @RequiresPermission} takes one permission, so the endpoints are {@code @PublicEndpoint} (authenticated) and
 * this class decides: none of the four held = 403, the employee outside every scope = 404.
 */
@Component
public class AppraisalAccess {

    /** The permissions that let a user read an appraisal. */
    public static final List<String> READ = List.of(PeoplePermissions.APPRAISAL_VIEW,
            PeoplePermissions.APPRAISAL_UPDATE, PeoplePermissions.APPRAISAL_REVIEW,
            PeoplePermissions.APPRAISAL_CALIBRATE);

    /** Reason of the {@code @PublicEndpoint} handlers that delegate to this class. */
    public static final String REASON = "PPL-P2C-05: any of hr.appraisal.view|update|review|calibrate, checked by "
            + "AppraisalAccess in the service (403 none held, 404 out of scope)";

    private final AuthorizationService authz;
    private final EmployeeAccess access;

    public AppraisalAccess(AuthorizationService authz, EmployeeAccess access) {
        this.authz = authz;
        this.access = access;
    }

    /** The permissions that let a user steer an appraisal: the line manager or HR (PPL-P2C-06/08). */
    public static final List<String> MANAGE = List.of(PeoplePermissions.APPRAISAL_REVIEW,
            PeoplePermissions.APPRAISAL_UPDATE);

    /** Reason of the {@code @PublicEndpoint} handlers open to the line manager or HR. */
    public static final String MANAGE_REASON = "PPL-P2C-06/08: hr.appraisal.review (line manager) or "
            + "hr.appraisal.update (HR), checked in the service (403 none held, 404 out of scope)";

    /** 403 when the user holds none of {@code permissions}. */
    public void requireAnyOf(List<String> permissions) {
        if (permissions.stream().noneMatch(authz::hasPermission)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "permission-required", "Needs one of " + permissions);
        }
    }

    /** 403 when the user holds none of {@link #READ}. */
    public void requireAnyHeld() {
        if (READ.stream().noneMatch(authz::hasPermission)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "permission-required",
                    "Reading appraisals needs one of " + READ);
        }
    }

    /** Is the employment in the scope of at least one of {@link #READ}? */
    public boolean canRead(UUID employmentId, LocalDate asOf) {
        return access.canAny(READ, employmentId, asOf);
    }

    /** Is the employment in the scope of one of {@code permissions}? */
    public boolean canAny(List<String> permissions, UUID employmentId, LocalDate asOf) {
        return access.canAny(permissions, employmentId, asOf);
    }

    /** The union of the scopes of {@link #READ} as SQL over {@link EmployeeAccess#EMPLOYMENT_SCOPE_JOIN}. */
    public SqlFragment readScope(LocalDate asOf) {
        List<String> parts = new ArrayList<>();
        Map<String, Object> params = new HashMap<>();
        int i = 0;
        for (String p : READ) {
            SqlFragment f = access.scope(p, asOf, "rs" + i++);
            parts.add("(" + f.sql() + ")");
            params.putAll(f.params());
        }
        return new SqlFragment("(" + String.join(" or ", parts) + ")", params);
    }
}
