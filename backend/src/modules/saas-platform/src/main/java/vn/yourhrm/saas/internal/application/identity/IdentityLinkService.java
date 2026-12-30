package vn.yourhrm.saas.internal.application.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.identity.IdentityLinkStore;
import vn.yourhrm.saas.internal.infra.identity.IdentityLinkStore.LinkRow;
import vn.yourhrm.saas.internal.infra.identity.IdentityLinkStore.Redeemed;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.common.audit.TenantAuditTrail;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantRealms;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * One person, accounts in several tenants (BR-SAAS-044). Accounts are never joined behind the person's back: they ask
 * for a one-time code while signed in to the account to link (tenant B), then enter it, with a fresh MFA sign-in, while
 * signed in to their other account (tenant A, identity I). The account in B then uses identity I (Core's
 * {@code user_account.identity_id}), I joins B's Organization and B's former identity is disabled; an unlink restores
 * it. Both tenants' audit stores get the event. Shared-realm tenants only: a dedicated tenant has its own realm.
 */
@Service
public class IdentityLinkService {

    private static final Logger log = LoggerFactory.getLogger(IdentityLinkService.class);
    static final int CODE_MINUTES = 15;
    private static final char[] ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    public record LinkCode(String code, Instant expiresAt) {
    }

    /** A tenant the signed-in person can switch to (or is in), from their links. */
    public record TenantChoice(UUID tenantId, String slug, String name, boolean current) {
    }

    /** One link as the person sees it. */
    public record LinkView(UUID id, UUID homeTenantId, String homeName, UUID targetTenantId, String targetName,
            Instant linkedAt) {
    }

    private final IdentityLinkStore store;
    private final IdentityProvider idp;
    private final ObjectProvider<TenantUserDirectory> directory;
    private final ObjectProvider<TenantAuditTrail> audit;
    private final TenantRealms realms;
    private final StepUp stepUp;
    private final BusinessClock clock;
    private final TransactionTemplate tx;

    public IdentityLinkService(IdentityLinkStore store, IdentityProvider idp,
            ObjectProvider<TenantUserDirectory> directory, ObjectProvider<TenantAuditTrail> audit, TenantRealms realms,
            StepUp stepUp, BusinessClock clock, @Qualifier(SaasDb.TX) PlatformTransactionManager tm) {
        this.store = store;
        this.idp = idp;
        this.directory = directory;
        this.audit = audit;
        this.realms = realms;
        this.stepUp = stepUp;
        this.clock = clock;
        this.tx = new TransactionTemplate(tm);
    }

    /** Step 1, signed in to the account to link: a one-time code (15 minutes; only its hash is stored). */
    public LinkCode offer() {
        TenantContext ctx = TenantContext.current();
        UUID identity = identity(ctx);
        requireSharedRealm(ctx.tenantId());
        String code = code();
        Instant expires = clock.now().plus(CODE_MINUTES, ChronoUnit.MINUTES);
        tx.executeWithoutResult(s -> store.offer(ctx.userAccountId(), identity, hash(code), CODE_MINUTES));
        appendAudit(ctx.tenantId(), "IDENTITY_LINK_OFFERED", ctx.userAccountId(), Map.of());
        return new LinkCode(code, expires);
    }

    /**
     * Step 2, signed in to the other account with a fresh MFA sign-in: links the account the code was made for to this
     * identity. 422 {@code invalid-link-code} / {@code link-same-account}, 409 {@code already-linked}.
     */
    public LinkView redeem(String code) {
        stepUp.require();
        TenantContext ctx = TenantContext.current();
        UUID identity = identity(ctx);
        requireSharedRealm(ctx.tenantId());
        if (code == null || code.isBlank()) {
            throw ApiException.unprocessable("invalid-link-code", "Enter the link code");
        }
        Redeemed r;
        try {
            r = tx.execute(s -> store.redeem(hash(normalise(code)), identity));
        } catch (IdentityLinkStore.Refused e) {
            throw switch (e.sqlState() == null ? "" : e.sqlState()) {
                case "22023" -> ApiException.unprocessable("link-same-account",
                        "The code was made by this account: sign in to your other account to enter it");
                case "23505" -> ApiException.conflict("already-linked",
                        "Your identity is already linked to an account of that tenant");
                default -> ApiException.unprocessable("invalid-link-code", "The link code is wrong or expired");
            };
        }
        requireSharedRealm(r.targetTenantId());
        try {
            idp.addMember(r.targetTenantId(), identity);
            inTenant(r.targetTenantId(), () -> {
                directory.getObject().linkIdentity(r.targetTenantId(), r.targetUserAccountId(), identity);
                return null;
            });
            // the account's former identity can no longer sign in; kept so an unlink restores it
            idp.setEnabled(r.previousIdentityId(), false);
            idp.logout(r.previousIdentityId());
        } catch (RuntimeException ex) {
            log.warn("Linking account {} of tenant {} to identity {} failed: {}", r.targetUserAccountId(),
                    r.targetTenantId(), identity, ex.getMessage());
            restore(r, identity, "LINK_FAILED");
            throw new ApiException(HttpStatus.BAD_GATEWAY, "identity-provider-unavailable",
                    "The accounts could not be linked; nothing was changed. Try again later");
        }
        appendAudit(r.targetTenantId(), "IDENTITY_LINKED", r.targetUserAccountId(),
                Map.of("homeTenantId", ctx.tenantId().toString()));
        appendAudit(ctx.tenantId(), "IDENTITY_LINKED", ctx.userAccountId(),
                Map.of("targetTenantId", r.targetTenantId().toString()));
        return links().stream().filter(l -> l.id().equals(r.id())).findFirst().orElseThrow();
    }

    /** The signed-in person's links. */
    public List<LinkView> links() {
        UUID identity = identity(TenantContext.current());
        return tx.execute(s -> store.linksOf(identity)).stream()
                .map(l -> new LinkView(l.id(), l.homeTenantId(), l.homeName(), l.targetTenantId(), l.targetName(),
                        l.linkedAt()))
                .toList();
    }

    /** The tenants the person can switch between (the current one first); just the current one without links. */
    public List<TenantChoice> tenants() {
        TenantContext ctx = TenantContext.current();
        UUID identity = identity(ctx);
        Map<UUID, TenantChoice> out = new LinkedHashMap<>();
        List<LinkRow> rows = tx.execute(s -> store.linksOf(identity));
        for (LinkRow l : rows) {
            put(out, l.homeTenantId(), l.homeSlug(), l.homeName(), ctx.tenantId());
            put(out, l.targetTenantId(), l.targetSlug(), l.targetName(), ctx.tenantId());
        }
        if (!out.containsKey(ctx.tenantId())) {
            String[] self = tx.execute(s -> store.self(ctx.tenantId())).orElse(new String[] {null, null});
            put(out, ctx.tenantId(), self[0], self[1], ctx.tenantId());
        }
        List<TenantChoice> list = new ArrayList<>(out.values());
        list.sort((a, b) -> Boolean.compare(b.current(), a.current()));
        return list;
    }

    /** Unlinks: the account goes back to its own identity (re-enabled), this identity leaves that tenant. */
    public void unlink(UUID id) {
        stepUp.require();
        UUID identity = identity(TenantContext.current());
        Redeemed r = tx.execute(s -> store.end(id, identity, "UNLINKED_BY_USER"))
                .orElseThrow(() -> ApiException.notFound("identity link", id));
        repoint(r, identity);
        appendAudit(r.targetTenantId(), "IDENTITY_UNLINKED", r.targetUserAccountId(), Map.of());
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private void restore(Redeemed r, UUID identity, String reason) {
        try {
            tx.execute(s -> store.end(r.id(), identity, reason));
            repoint(r, identity);
        } catch (RuntimeException ex) {
            log.error("Undoing the failed link {} needs attention: {}", r.id(), ex.getMessage());
        }
    }

    private void repoint(Redeemed r, UUID identity) {
        inTenant(r.targetTenantId(), () -> {
            directory.getObject().linkIdentity(r.targetTenantId(), r.targetUserAccountId(), r.previousIdentityId());
            return null;
        });
        idp.setEnabled(r.previousIdentityId(), true);
        idp.removeMember(r.targetTenantId(), identity);
    }

    private void requireSharedRealm(UUID tenantId) {
        if (realms.dedicatedRealm(tenantId).isPresent()) {
            throw ApiException.unprocessable("link-dedicated-tenant",
                    "Accounts of a tenant with its own sign-in realm cannot be linked");
        }
    }

    private void appendAudit(UUID tenantId, String action, UUID userAccountId, Map<String, String> details) {
        TenantAuditTrail trail = audit.getIfAvailable();
        if (trail != null) {
            trail.append(tenantId, null, null, action, "user_account", userAccountId, details);
        }
    }

    private static void put(Map<UUID, TenantChoice> out, UUID id, String slug, String name, UUID current) {
        out.putIfAbsent(id, new TenantChoice(id, slug, name, id.equals(current)));
    }

    private static UUID identity(TenantContext ctx) {
        if (ctx.identityId() == null || ctx.userAccountId() == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "identity-required", "Sign in with your own account");
        }
        return UUID.fromString(ctx.identityId());
    }

    static String code() {
        char[] c = new char[10];
        for (int i = 0; i < c.length; i++) {
            c[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
        }
        return new String(c, 0, 5) + "-" + new String(c, 5, 5);
    }

    static String normalise(String code) {
        String s = code.strip().toUpperCase(Locale.ROOT).replace(" ", "");
        return s.length() == 10 && s.indexOf('-') < 0 ? s.substring(0, 5) + "-" + s.substring(5) : s;
    }

    static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> T inTenant(UUID tenantId, Callable<T> op) {
        try {
            return TenantContext.callWith(new TenantContext(tenantId, null, null, null, null), op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
