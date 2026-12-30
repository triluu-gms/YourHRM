package vn.yourhrm.saas.internal.application.privacy;

import java.time.Period;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.privacy.PlatformPrivacyStore;
import vn.yourhrm.saas.internal.infra.privacy.RetentionStore.PolicyRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * The platform retention register (US-SAAS-039, BR-SAAS-079; D-04 retention periods {@code [verify-legal]}): one
 * row per data category (the categories the modules' inventory entries point to; Core's document retention classes
 * are categories too) with the retention period, the statutory floor, the anchor event and the action at expiry.
 * Maintained by the legal publisher in the operator back-office, read-only for tenants. Phase 1 only documents the
 * floors: the retention job that acts on them is BR-SAAS-082 (P2). {@code retention_period >= legal_floor} is
 * checked here and by the DB.
 */
@Service
public class RetentionAdminService {

    static final Set<String> ANCHORS = Set.of("EMPLOYMENT_END", "RECORD_DATE", "LAST_ACTIVITY");
    static final Set<String> ACTIONS = Set.of("PURGE", "ANONYMISE", "CRYPTO_SHRED", "ARCHIVE");

    public record PolicyRequest(String retentionPeriod, String legalFloor, String anchorEvent, String action) {
    }

    /** BR-SAAS-082 / D-dev2-12: switch a category from counting to applying, with the reason (PO + DPO decision). */
    public record ApplyRequest(Boolean enabled, String reason) {
    }

    private final PlatformPrivacyStore store;
    private final JsonMapper json;

    public RetentionAdminService(PlatformPrivacyStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    @PlatformTransactional(readOnly = true)
    public List<PolicyRow> list() {
        return store.globalPolicies();
    }

    @PlatformTransactional
    public PolicyRow put(String category, PolicyRequest r) {
        if (category == null || !category.matches("^[A-Z][A-Z0-9_]*$")) {
            throw ApiException.unprocessable("invalid-category", "data category is UPPER_SNAKE_CASE");
        }
        if (r == null || !ANCHORS.contains(r.anchorEvent()) || !ACTIONS.contains(r.action())) {
            throw ApiException.unprocessable("invalid-policy", "anchorEvent " + ANCHORS + ", action " + ACTIONS);
        }
        Period period = period(r.retentionPeriod(), "retentionPeriod");
        if (r.legalFloor() != null) {
            Period floor = period(r.legalFloor(), "legalFloor");
            if (months(period) < months(floor)) {
                throw ApiException.unprocessable("below-legal-floor",
                        "The retention period cannot be shorter than the statutory floor");
            }
        }
        try {
            store.upsertGlobalPolicy(category, r.retentionPeriod(), r.legalFloor(), r.anchorEvent(), r.action());
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMessage()).contains("retention_policy_max_ck")) {
                // REC-P2C-02: a category with a ceiling (e.g. CANDIDATE 12 months) is never kept longer
                throw ApiException.unprocessable("above-maximum-retention",
                        "The retention period cannot be longer than the category's ceiling");
            }
            throw ApiException.unprocessable("below-legal-floor", "The database refused the policy");
        }
        store.audit(PlatformContext.operatorId(), null, "privacy.RetentionPolicySet", json.writeValueAsString(
                Map.of("category", category, "retentionPeriod", r.retentionPeriod(),
                        "legalFloor", String.valueOf(r.legalFloor()), "action", r.action())));
        return store.globalPolicies().stream().filter(p -> p.dataCategory().equals(category)).findFirst()
                .orElseThrow();
    }

    /**
     * Lets the retention job apply (or only count again) {@code category}: the platform row and every tenant
     * override; a reason is required (the PO + DPO decision, e.g. its reference) and goes to the platform audit. The
     * job still applies nothing while {@code yhrm.saas.lifecycle.retention-apply} is false.
     */
    @PlatformTransactional
    public PolicyRow setApply(String category, ApplyRequest r) {
        if (r == null || r.enabled() == null) {
            throw ApiException.unprocessable("enabled-required", "enabled is true or false");
        }
        if (r.reason() == null || r.reason().isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        PolicyRow row = store.globalPolicies().stream().filter(p -> p.dataCategory().equals(category)).findFirst()
                .orElseThrow(() -> ApiException.notFound("retention-policy", category));
        int changed = store.setApplyEnabled(category, r.enabled());
        if (changed > 0) {
            store.audit(PlatformContext.operatorId(), null, "privacy.RetentionApplySet", json.writeValueAsString(
                    Map.of("category", category, "enabled", r.enabled(), "reason", r.reason().strip(),
                            "rows", changed)));
        }
        return new PolicyRow(row.dataCategory(), row.retentionPeriod(), row.legalFloor(), row.anchorEvent(),
                row.action(), true, r.enabled());
    }

    private static Period period(String iso, String field) {
        try {
            Period p = Period.parse(iso);
            if (p.isNegative() || p.isZero()) {
                throw ApiException.unprocessable("invalid-period", field + " must be positive");
            }
            return p;
        } catch (DateTimeParseException | NullPointerException e) {
            throw ApiException.unprocessable("invalid-period", field + " is an ISO-8601 period such as P10Y");
        }
    }

    private static long months(Period p) {
        return p.toTotalMonths() * 31 + p.getDays();
    }
}
