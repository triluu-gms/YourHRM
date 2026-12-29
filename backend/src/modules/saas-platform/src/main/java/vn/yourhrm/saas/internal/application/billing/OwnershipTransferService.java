package vn.yourhrm.saas.internal.application.billing;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.api.TenantOwnership;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.billing.OwnershipTransferStore;
import vn.yourhrm.saas.internal.infra.billing.OwnershipTransferStore.Transfer;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.TenantRow;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Transfer of a tenant's ownership (BR-SAAS-020). Approved by the current Tenant Owner, who starts it (step-up) and
 * names an active user of the tenant who accepts it (step-up); or, when the owner cannot be reached, verified by the
 * vendor: a commercial admin records the legal-authority documents, another operator approves (four eyes) and the
 * current owner is told. Completion moves Core's TENANT_OWNER role ({@link TenantOwnership}) and the tenant's owner
 * identity. Self-service writes run under {@link SelfService}.
 */
@Service
public class OwnershipTransferService {

    static final Duration ACCEPT_WITHIN = Duration.ofDays(7);
    static final Duration APPROVE_WITHIN = Duration.ofDays(30);

    private final OwnershipTransferStore store;
    private final TenantStore tenants;
    private final TenantUserDirectory directory;
    private final TenantOwnership ownership;
    private final BillingNotices notices;
    private final PlatformAudit audit;
    private final BusinessClock clock;
    private final TransactionTemplate tx;

    public OwnershipTransferService(OwnershipTransferStore store, TenantStore tenants, TenantUserDirectory directory,
            TenantOwnership ownership, BillingNotices notices, PlatformAudit audit, BusinessClock clock,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager tm) {
        this.store = store;
        this.tenants = tenants;
        this.directory = directory;
        this.ownership = ownership;
        this.notices = notices;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(tm);
    }

    /** The owner names the new owner. {@code requester}: the owner's user account; called under SelfService. */
    public Transfer start(UUID tenantId, UUID requester, UUID toUser, String reason, String stepUp) {
        if (toUser == null || reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("invalid-transfer", "toUserAccountId and reason are required");
        }
        DirectoryUser from = user(tenantId, requester).orElseThrow(() -> forbidden("not-owner",
                "Only the Tenant Owner transfers the ownership"));
        DirectoryUser to = activeTarget(tenantId, toUser, requester);
        return tx.execute(s -> {
            TenantRow t = tenants.tenant(tenantId).orElseThrow();
            if (from.identityId() == null || !from.identityId().equals(t.ownerIdentityId())) {
                throw forbidden("not-owner", "Only the Tenant Owner transfers the ownership");
            }
            noOpen(tenantId);
            UUID id = store.insert(tenantId, "OWNER_INITIATED", "PENDING_ACCEPTANCE", from.userAccountId(),
                    from.identityId(), to.userAccountId(), to.identityId(), reason.strip(), null, requester, null,
                    "owner:" + stepUp, clock.now().plus(ACCEPT_WITHIN));
            audit.record("OWNERSHIP_TRANSFER_STARTED", tenantId, Map.of("transferId", id.toString(),
                    "to", to.userAccountId().toString()));
            if (to.email() != null) {
                notices.send(tenantId, "OWNERSHIP_TRANSFER_OFFERED", id, to.email(),
                        "Đề nghị nhận quyền Chủ tài khoản YourHRM / Ownership transfer offered",
                        """
                                %s đề nghị chuyển quyền Chủ tài khoản YourHRM của %s cho bạn. Đăng nhập và xác nhận
                                trong 7 ngày (mục Thuê bao > Chuyển quyền sở hữu).

                                %s offers you the ownership of the YourHRM account %s. Sign in and accept within 7 days.
                                """.formatted(from.displayName(), t.name(), from.displayName(), t.name()));
            }
            return store.get(tenantId, id).orElseThrow();
        });
    }

    /** The named user accepts: the ownership moves. Called under SelfService. */
    public Transfer accept(UUID tenantId, UUID transferId, UUID user, String stepUp) {
        Transfer tr = tx.execute(s -> {
            Transfer x = store.lock(tenantId, transferId).orElseThrow(() -> ApiException.notFound("transfer", transferId));
            if (!"PENDING_ACCEPTANCE".equals(x.status()) || !x.toUserId().equals(user)) {
                throw ApiException.conflict("transfer-not-pending", "This transfer is not waiting for you");
            }
            if (x.expiresAt().isBefore(clock.now())) {
                store.decide(tenantId, transferId, "EXPIRED", null, "not accepted in time", false, null);
                return null;
            }
            return x;
        });
        if (tr == null) {
            throw new ApiException(HttpStatus.GONE, "transfer-expired", "The transfer offer expired", Map.of());
        }
        activeTarget(tenantId, user, null);
        return complete(tr, null, "new-owner:" + stepUp);
    }

    /** The owner withdraws a transfer that was not accepted yet. Called under SelfService. */
    public Transfer cancel(UUID tenantId, UUID transferId, UUID requester) {
        return tx.execute(s -> {
            Transfer x = store.lock(tenantId, transferId).orElseThrow(() -> ApiException.notFound("transfer", transferId));
            if (!"PENDING_ACCEPTANCE".equals(x.status()) || !requester.equals(x.requestedByUser())) {
                throw ApiException.conflict("transfer-not-pending", "Only an open transfer you started is withdrawn");
            }
            store.decide(tenantId, transferId, "CANCELLED", null, "withdrawn by the owner", false, null);
            audit.record("OWNERSHIP_TRANSFER_CANCELLED", tenantId, Map.of("transferId", transferId.toString()));
            return store.get(tenantId, transferId).orElseThrow();
        });
    }

    // ------------------------------------------------------------------------------------------------ vendor path

    /** A commercial admin records a vendor-verified transfer (the owner cannot be reached). Operator call. */
    public Transfer requestVerified(UUID tenantId, UUID toUser, String reason, String evidenceRef) {
        if (toUser == null || reason == null || reason.isBlank() || evidenceRef == null || evidenceRef.isBlank()) {
            throw ApiException.unprocessable("invalid-transfer",
                    "toUserAccountId, reason and evidenceRef (documents proving legal authority) are required");
        }
        DirectoryUser to = activeTarget(tenantId, toUser, null);
        UUID operator = PlatformContext.operatorId();
        return tx.execute(s -> {
            TenantRow t = tenants.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
            noOpen(tenantId);
            DirectoryUser from = currentOwner(tenantId, t.ownerIdentityId());
            UUID id = store.insert(tenantId, "VENDOR_VERIFIED", "PENDING_APPROVAL",
                    from == null ? null : from.userAccountId(), t.ownerIdentityId(), to.userAccountId(),
                    to.identityId(), reason.strip(), evidenceRef.strip(), null, operator, null,
                    clock.now().plus(APPROVE_WITHIN));
            audit.record("OWNERSHIP_TRANSFER_REQUESTED", tenantId, Map.of("transferId", id.toString(),
                    "evidenceRef", evidenceRef.strip()));
            if (from != null && from.email() != null) {
                notices.send(tenantId, "OWNERSHIP_TRANSFER_NOTICE", id, from.email(),
                        "Yêu cầu chuyển quyền Chủ tài khoản YourHRM / Ownership transfer requested",
                        """
                                YourHRM nhận được yêu cầu chuyển quyền Chủ tài khoản của %s, kèm giấy tờ chứng minh
                                thẩm quyền pháp lý. Nếu bạn không đồng ý, hãy liên hệ bộ phận hỗ trợ ngay.

                                YourHRM received a request, with documents of legal authority, to transfer the ownership
                                of %s. If you object, contact support at once.
                                """.formatted(t.name(), t.name()));
            }
            return store.get(tenantId, id).orElseThrow();
        });
    }

    /** Another operator approves (four eyes) and the ownership moves; or rejects with a note. Operator call. */
    public Transfer decideVerified(UUID tenantId, UUID transferId, boolean approve, String note) {
        UUID operator = PlatformContext.operatorId();
        Transfer tr = tx.execute(s -> {
            Transfer x = store.lock(tenantId, transferId).orElseThrow(() -> ApiException.notFound("transfer", transferId));
            if (!"PENDING_APPROVAL".equals(x.status())) {
                throw ApiException.conflict("transfer-not-pending", "The transfer is " + x.status());
            }
            if (operator == null || operator.equals(x.requestedByOperator())) {
                throw forbidden("four-eyes", "Another operator than the requester decides");
            }
            if (!approve) {
                if (note == null || note.isBlank()) {
                    throw ApiException.unprocessable("reason-required", "A rejection needs a note");
                }
                store.decide(tenantId, transferId, "REJECTED", operator, note.strip(), false, null);
                audit.record("OWNERSHIP_TRANSFER_REJECTED", tenantId, Map.of("transferId", transferId.toString()));
                return null;
            }
            return x;
        });
        if (tr == null) {
            return tx.execute(s -> store.get(tenantId, transferId).orElseThrow());
        }
        activeTarget(tenantId, tr.toUserId(), null);
        return complete(tr, operator, null);
    }

    public List<Transfer> list(UUID tenantId) {
        return tx.execute(s -> store.list(tenantId));
    }

    @SaasTransactional(readOnly = true)
    public List<Transfer> own() {
        return store.own();
    }

    // ------------------------------------------------------------------------------------------------ internals

    private Transfer complete(Transfer tr, UUID operator, String stepUp) {
        inTenant(tr.tenantId(), () -> ownership.moveOwnerRole(tr.fromUserId(), tr.toUserId()));
        return tx.execute(s -> {
            tenants.setOwner(tr.tenantId(), tr.toIdentityId());
            store.decide(tr.tenantId(), tr.id(), "COMPLETED", operator, null, true, stepUp);
            audit.record("OWNERSHIP_TRANSFERRED", tr.tenantId(), Map.of("transferId", tr.id().toString(),
                    "path", tr.path(), "to", tr.toUserId().toString()));
            DirectoryUser former = tr.fromUserId() == null ? null : user(tr.tenantId(), tr.fromUserId()).orElse(null);
            if (former != null && former.email() != null) {
                notices.send(tr.tenantId(), "OWNERSHIP_TRANSFERRED", tr.id(), former.email(),
                        "Quyền Chủ tài khoản YourHRM đã được chuyển / Ownership transferred",
                        """
                                Quyền Chủ tài khoản YourHRM đã được chuyển cho người dùng khác; bạn không còn vai trò
                                Chủ tài khoản. Nếu đây không phải yêu cầu của bạn, hãy liên hệ bộ phận hỗ trợ ngay.

                                The ownership of the YourHRM account was transferred; you are no longer its owner.
                                """);
            }
            return store.get(tr.tenantId(), tr.id()).orElseThrow();
        });
    }

    private static ApiException forbidden(String code, String message) {
        return new ApiException(HttpStatus.FORBIDDEN, code, message, Map.of());
    }

    private void noOpen(UUID tenantId) {
        if (store.open(tenantId).isPresent()) {
            throw ApiException.conflict("transfer-open", "An ownership transfer of this tenant is already open");
        }
    }

    private DirectoryUser activeTarget(UUID tenantId, UUID userId, UUID notThisOne) {
        DirectoryUser u = user(tenantId, userId).orElseThrow(() -> ApiException.unprocessable("unknown-user",
                "The new owner must be a user of the tenant"));
        if (!"ACTIVE".equals(u.status()) || u.identityId() == null) {
            throw ApiException.unprocessable("user-not-active", "The new owner must be an active, signed-in user");
        }
        if (userId.equals(notThisOne)) {
            throw ApiException.unprocessable("same-owner", "The new owner is another user");
        }
        return u;
    }

    private DirectoryUser currentOwner(UUID tenantId, UUID identity) {
        if (identity == null) {
            return null;
        }
        return inTenantCall(tenantId, () -> directory.withIdentity(tenantId).stream()
                .filter(u -> identity.equals(u.identityId())).findFirst().orElse(null));
    }

    private java.util.Optional<DirectoryUser> user(UUID tenantId, UUID userId) {
        return inTenantCall(tenantId, () -> directory.find(tenantId, userId));
    }

    private static void inTenant(UUID tenantId, Runnable op) {
        inTenantCall(tenantId, () -> {
            op.run();
            return null;
        });
    }

    private static <T> T inTenantCall(UUID tenantId, java.util.concurrent.Callable<T> op) {
        try {
            if (TenantContext.optional().map(c -> c.tenantId().equals(tenantId)).orElse(false)) {
                return op.call();
            }
            return TenantContext.callWith(new TenantContext(tenantId, null, null, "ownership-" + Ids.newId(),
                    "vi-VN"), op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
