package vn.yourhrm.saas.internal.application.lifecycle;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.Hold;
import vn.yourhrm.saas.internal.infra.lifecycle.OffboardingStore;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Legal holds (P8 exception; BR-SAAS-019 / 082): a TENANT hold stops the tenant purge (placed and released by an
 * operator, e.g. at the request of an authority); a CATEGORY or SUBJECT hold stops the retention job for that data
 * (placed by the tenant's DPO or an operator). A hold is released with a reason, never deleted. Operator actions go to
 * the platform audit; the tenant's to the row audit of {@code saas.legal_hold} through the saas pool.
 */
@Service
public class LegalHoldService {

    static final Set<String> SCOPES = Set.of("TENANT", "CATEGORY", "SUBJECT");

    public record HoldRequest(String scope, String dataCategory, String subjectType, UUID subjectId, String reason,
            String reference) {
    }

    private final LifecycleStore platformStore;
    private final OffboardingStore tenantStore;
    private final PlatformAudit audit;
    private final TransactionTemplate platformTx;
    private final TransactionTemplate saasTx;

    public LegalHoldService(LifecycleStore platformStore, OffboardingStore tenantStore, PlatformAudit audit,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm,
            @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm) {
        this.platformStore = platformStore;
        this.tenantStore = tenantStore;
        this.audit = audit;
        this.platformTx = new TransactionTemplate(platformTm);
        this.saasTx = new TransactionTemplate(saasTm);
    }

    // ---------------------------------------------------------------- tenant (DPO)

    public List<Hold> myHolds(boolean activeOnly) {
        return saasTx.execute(st -> tenantStore.holds(activeOnly));
    }

    public Hold placeAsTenant(HoldRequest r) {
        validate(r);
        if ("TENANT".equals(r.scope())) {
            throw ApiException.unprocessable("invalid-scope", "A TENANT hold is placed by the platform operator");
        }
        return saasTx.execute(st -> {
            UUID id = tenantStore.insertHold(r.scope(), category(r), subjectType(r), subjectId(r), r.reason().strip(),
                    clean(r.reference()), TenantContext.current().userAccountId());
            return tenantStore.holds(false).stream().filter(h -> h.id().equals(id)).findFirst().orElseThrow();
        });
    }

    public Hold releaseAsTenant(UUID id, String reason) {
        requireReason(reason);
        return saasTx.execute(st -> {
            if (tenantStore.releaseHold(id, TenantContext.current().userAccountId(), reason.strip()) == 0) {
                throw ApiException.conflict("hold-not-releasable",
                        "The hold does not exist, is released already or is a TENANT hold");
            }
            return tenantStore.holds(false).stream().filter(h -> h.id().equals(id)).findFirst().orElseThrow();
        });
    }

    // ---------------------------------------------------------------- operator

    public List<Hold> holds(UUID tenantId, boolean activeOnly) {
        return platformTx.execute(st -> platformStore.holds(tenantId, activeOnly));
    }

    public Hold placeAsOperator(UUID tenantId, HoldRequest r) {
        validate(r);
        return platformTx.execute(st -> {
            platformStore.tenantDates(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
            UUID id = platformStore.insertHold(tenantId, r.scope(), category(r), subjectType(r), subjectId(r),
                    r.reason().strip(), clean(r.reference()), "OPERATOR", PlatformContext.operatorId());
            audit.record("LEGAL_HOLD_PLACED", tenantId, Map.of("holdId", id.toString(), "scope", r.scope(),
                    "reason", r.reason().strip()));
            return platformStore.holds(tenantId, false).stream().filter(h -> h.id().equals(id)).findFirst()
                    .orElseThrow();
        });
    }

    public Hold releaseAsOperator(UUID tenantId, UUID id, String reason) {
        requireReason(reason);
        return platformTx.execute(st -> {
            if (platformStore.releaseHold(tenantId, id, PlatformContext.operatorId(), reason.strip()) == 0) {
                throw ApiException.conflict("hold-not-releasable", "The hold does not exist or is released already");
            }
            audit.record("LEGAL_HOLD_RELEASED", tenantId, Map.of("holdId", id.toString(), "reason", reason.strip()));
            return platformStore.holds(tenantId, false).stream().filter(h -> h.id().equals(id)).findFirst()
                    .orElseThrow();
        });
    }

    // ---------------------------------------------------------------- helpers

    private static void validate(HoldRequest r) {
        if (r == null || !SCOPES.contains(r.scope())) {
            throw ApiException.unprocessable("invalid-scope", "scope is one of " + SCOPES);
        }
        requireReason(r.reason());
        if ("CATEGORY".equals(r.scope()) && (r.dataCategory() == null || !r.dataCategory().matches("^[A-Z][A-Z0-9_]*$"))) {
            throw ApiException.unprocessable("invalid-category", "dataCategory is an UPPER_SNAKE_CASE retention category");
        }
        if ("SUBJECT".equals(r.scope()) && (r.subjectId() == null
                || !Set.of("PERSON", "CANDIDATE").contains(r.subjectType()))) {
            throw ApiException.unprocessable("invalid-subject", "subjectType PERSON | CANDIDATE and subjectId");
        }
    }

    private static void requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
    }

    private static String category(HoldRequest r) {
        return "CATEGORY".equals(r.scope()) ? r.dataCategory() : null;
    }

    private static String subjectType(HoldRequest r) {
        return "SUBJECT".equals(r.scope()) ? r.subjectType() : null;
    }

    private static UUID subjectId(HoldRequest r) {
        return "SUBJECT".equals(r.scope()) ? r.subjectId() : null;
    }

    private static String clean(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
