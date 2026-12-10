package vn.yourhrm.saas.internal.application.tenant;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.TenantBootstrap;
import vn.yourhrm.saas.api.TenantBootstrap.FirstLegalEntity;
import vn.yourhrm.saas.api.TenantBootstrap.OwnerAccount;
import vn.yourhrm.saas.api.TenantProvisioned;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService.AddModule;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService.AssignSubscription;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle.Status;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.PlatformOutbox;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.BillingParty;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.Run;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Assisted provisioning of a tenant from the back-office (BR-SAAS-003, US-SAAS-004, P2 of the BRD), as an
 * orchestrated saga (ADR-0019). A SHARED tenant (default) signs in through the shared Keycloak realm; a DEDICATED
 * tenant gets its own realm {@code yhrm-t-<slug>} (SP-8 decision c, {@code saas.tenant.identity_realm}), so its
 * password, lockout and session policy are enforced by Keycloak for it alone. The data placement of a DEDICATED
 * tenant (its own cluster, ADR-0036, BR-SAAS-022) is the {@code clusterId} the operator names, the pool by default. Every step commits on its own and is recorded in {@code saas.provisioning_run}, so
 * {@code GET …/provisioning-runs/{id}} shows the progress:
 * <ol>
 *   <li>TENANT: tenant row (PROVISIONING), placement, settings, billing party, subscription and module items;</li>
 *   <li>IDENTITY: the DEDICATED tenant's own realm, then the Keycloak Organization and owner user in the tenant's
 *       realm ({@link IdentityProvisioning});</li>
 *   <li>REFERENCE_DATA, LEGAL_ENTITY, OWNER_ACCOUNT: Core, through {@link TenantBootstrap}, in the tenant's context;</li>
 *   <li>LEGAL_PACK: the current published legal pack (packs are cumulative and global: the tenant reads it);</li>
 *   <li>ENTITLEMENTS: one BASELINE entitlement per baseline capability (R2-18);</li>
 *   <li>ACTIVATION: owner activation link, state TRIAL / ACTIVE, {@code saas.TenantProvisioned}.</li>
 * </ol>
 * Any failure compensates the completed steps in reverse order (owner account and legal entity discarded, Keycloak
 * user, Organization and dedicated realm deleted), cancels the subscription, retires the placement and moves the tenant to TERMINATED
 * with its slug freed, then alerts the operator (error log + {@code saas.platform_audit_event}). A provisioning is not
 * retried: the operator starts a new one.
 */
@Service
public class ProvisioningService {

    private static final Logger log = LoggerFactory.getLogger(ProvisioningService.class);
    private static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9-]{1,40}[a-z0-9]$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    public record BillingPartyInput(String buyerTaxCode, String buyerName, String buyerAddress, String einvoiceEmail,
            String einvoiceReceiver) {
    }

    public record LegalEntityInput(String code, String legalNameVi, String legalNameEn, String taxCode,
            String adminUnitCode, String addressLine) {
    }

    public record ModuleInput(String code, BigDecimal priceOverride, Integer committedSeats) {
    }

    public record SubscriptionInput(UUID planVersionId, String billingCycle, LocalDate startDate, LocalDate endDate,
            Integer committedSeats, List<ModuleInput> modules) {
    }

    public record OwnerInput(String email, String fullName, String locale) {
    }

    /**
     * The wizard (US-SAAS-004). {@code tier}: SHARED (default) or DEDICATED (own identity realm); {@code clusterId}:
     * the placement, default {@code yhrm.saas.provisioning.cluster-id}.
     */
    public record ProvisionTenant(String slug, String name, Boolean trial, String locale, String timeZone,
            BillingPartyInput billingParty, LegalEntityInput legalEntity, SubscriptionInput subscription,
            OwnerInput owner, String tier, String clusterId) {

        String tierOrDefault() {
            return tier == null || tier.isBlank() ? SHARED : tier;
        }

        boolean dedicated() {
            return DEDICATED.equals(tierOrDefault());
        }
    }

    public static final String SHARED = "SHARED";
    public static final String DEDICATED = "DEDICATED";

    public record StepView(String step, String status, Instant startedAt, Instant finishedAt, Map<String, Object> ref,
            String error) {
    }

    private static final List<String> STEPS = List.of("TENANT", "IDENTITY", "REFERENCE_DATA", "LEGAL_ENTITY",
            "OWNER_ACCOUNT", "LEGAL_PACK", "ENTITLEMENTS", "ACTIVATION");

    private final TenantStore store;
    private final CommercialStore commercialStore;
    private final CommercialAdminService commercial;
    private final TenantLifecycleService lifecycle;
    private final BillingPartyService billingParties;
    private final IdentityProvisioning identity;
    private final ObjectProvider<TenantBootstrap> bootstrap;
    private final PlatformOutbox outbox;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final BusinessClock clock;
    private final String clusterId;
    private final Duration activationLifespan;
    private final URI activationRedirect;
    private final Duration budget;

    public ProvisioningService(TenantStore store, CommercialStore commercialStore, CommercialAdminService commercial,
            TenantLifecycleService lifecycle, BillingPartyService billingParties, IdentityProvisioning identity,
            ObjectProvider<TenantBootstrap> bootstrap, PlatformOutbox outbox,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager tm, JsonMapper json, BusinessClock clock,
            @Value("${yhrm.saas.provisioning.cluster-id:pool-hcm-01}") String clusterId,
            @Value("${yhrm.saas.provisioning.activation-lifespan:72h}") Duration activationLifespan,
            @Value("${yhrm.saas.provisioning.activation-redirect:https://app.yourhrm.vn/activated}")
            URI activationRedirect,
            @Value("${yhrm.saas.provisioning.budget:10m}") Duration budget) {
        this.store = store;
        this.commercialStore = commercialStore;
        this.commercial = commercial;
        this.lifecycle = lifecycle;
        this.billingParties = billingParties;
        this.identity = identity;
        this.bootstrap = bootstrap;
        this.outbox = outbox;
        this.tx = new TransactionTemplate(tm);
        this.json = json;
        this.clock = clock;
        this.clusterId = clusterId;
        this.activationLifespan = activationLifespan;
        this.activationRedirect = activationRedirect;
        this.budget = budget;
    }

    public Duration activationLifespan() {
        return activationLifespan;
    }

    public URI activationRedirect() {
        return activationRedirect;
    }

    /** One run of the saga; mutable progress kept in memory and written after every step. */
    private final class Saga {
        final UUID tenantId = Ids.newId();
        final UUID runId = Ids.newId();
        final ProvisionTenant req;
        final List<StepView> steps = new ArrayList<>();
        final UUID operator = PlatformContext.operatorId();
        /** The tenant's own realm (DEDICATED), null = shared realm. */
        String realm;
        boolean realmCreated;
        String organizationId;
        UUID ownerIdentity;
        UUID legalEntityId;
        UUID ownerAccount;

        Saga(ProvisionTenant req) {
            this.req = req;
            this.realm = req.dedicated() ? identity.dedicatedRealmName(req.slug()) : null;
        }

        void record(String status, String error, boolean finished) {
            inPlatform(() -> {
                store.updateRun(tenantId, runId, status, json.writeValueAsString(steps), error, finished);
                return null;
            });
        }

        void step(String name, Callable<Map<String, Object>> body) throws Exception {
            Instant started = Instant.now();
            Map<String, Object> ref = body.call();
            steps.add(new StepView(name, "DONE", started, Instant.now(), ref == null ? Map.of() : ref, null));
            record("RUNNING", null, false);
        }

        <T> T inTenant(Callable<T> op) throws Exception {
            String locale = req.locale() == null ? "vi-VN" : req.locale();
            return TenantContext.callWith(new TenantContext(tenantId, null, null, "provisioning:" + runId, locale),
                    op);
        }
    }

    /** Runs the whole saga synchronously; returns the run (SUCCEEDED or ROLLED_BACK). */
    public Run provision(ProvisionTenant req) {
        validate(req);
        Saga s = new Saga(req);
        String step = STEPS.getFirst();
        try {
            inPlatform(() -> {
                tenantStep(s);
                return null;
            });
            s.steps.add(new StepView("TENANT", "DONE", Instant.now(), Instant.now(),
                    Map.of("tenantId", s.tenantId, "clusterId", cluster(req), "tier", req.tierOrDefault()), null));
            s.record("RUNNING", null, false);

            step = "IDENTITY";
            s.step(step, () -> {
                if (s.realm != null) {
                    identity.createRealm(s.tenantId, s.realm, req.name().strip());
                    s.realmCreated = true;
                }
                s.organizationId = identity.createOrganization(s.realm, s.tenantId, req.slug(), req.name());
                s.ownerIdentity = identity.inviteOwner(s.realm, s.organizationId, req.owner().email().strip(),
                        req.owner().fullName(), ownerLocale(req));
                inPlatform(() -> {
                    store.setOwner(s.tenantId, s.ownerIdentity);
                    return null;
                });
                Map<String, Object> ref = new java.util.LinkedHashMap<>();
                if (s.realm != null) {
                    ref.put("realm", s.realm);
                }
                ref.put("organizationId", s.organizationId);
                ref.put("ownerIdentityId", s.ownerIdentity);
                return ref;
            });
            TenantBootstrap core = bootstrap.getIfAvailable();
            if (core == null) {
                throw new IllegalStateException("No TenantBootstrap implementation (Core) is available");
            }
            step = "REFERENCE_DATA";
            s.step(step, () -> {
                s.inTenant(() -> {
                    core.seedReferenceData();
                    return null;
                });
                return Map.of();
            });
            step = "LEGAL_ENTITY";
            s.step(step, () -> {
                LegalEntityInput le = req.legalEntity();
                s.legalEntityId = s.inTenant(() -> core.createFirstLegalEntity(new FirstLegalEntity(le.code(),
                        le.legalNameVi(), le.legalNameEn(), le.taxCode(), le.adminUnitCode(), le.addressLine(),
                        req.subscription().startDate())));
                inPlatform(() -> {
                    UUID party = store.billingParties(s.tenantId).getFirst().id();
                    store.linkLegalEntities(s.tenantId, party, List.of(s.legalEntityId), s.operator);
                    return null;
                });
                return Map.of("legalEntityId", s.legalEntityId);
            });
            step = "OWNER_ACCOUNT";
            s.step(step, () -> {
                OwnerInput o = req.owner();
                s.ownerAccount = s.inTenant(() -> core.createOwnerAccount(new OwnerAccount(s.ownerIdentity,
                        o.email().strip().toLowerCase(), o.fullName(), o.email().strip(), ownerLocale(req))));
                return Map.of("userAccountId", s.ownerAccount);
            });
            step = "LEGAL_PACK";
            s.step(step, () -> {
                String pack = inPlatform(store::currentPack).orElseThrow(() -> new IllegalStateException(
                        "No PUBLISHED legal parameter pack: a tenant cannot run payroll without one"));
                return Map.of("pack", pack);
            });
            step = "ENTITLEMENTS";
            s.step(step, () -> {
                int n = inPlatform(() -> store.insertBaselineEntitlements(s.tenantId, req.subscription().startDate(),
                        s.operator));
                return Map.of("baselineEntitlements", n);
            });
            step = "ACTIVATION";
            s.step(step, () -> {
                identity.sendActivation(s.realm, s.ownerIdentity, activationLifespan, activationRedirect);
                return inPlatform(() -> {
                    UUID activation = store.insertActivation(s.tenantId, s.ownerIdentity, req.owner().email().strip(),
                            Instant.now().plus(activationLifespan), s.operator);
                    store.setPlacementState(s.tenantId, "ACTIVE");
                    String target = Boolean.TRUE.equals(req.trial()) ? TenantLifecycle.TRIAL : TenantLifecycle.ACTIVE;
                    lifecycle.transition(s.tenantId, new Status(target, null), "Provisioning run " + s.runId
                            + " completed", true);
                    outbox.publish(new TenantProvisioned(s.tenantId, req.slug(), req.tierOrDefault(), target,
                            s.legalEntityId,
                            modules(req), s.runId, clock.today()));
                    return Map.<String, Object>of("activationId", activation, "state", target);
                });
            });
            s.record("SUCCEEDED", null, true);
            Run run = inPlatform(() -> store.run(s.runId)).orElseThrow();
            if (run.durationMs() != null && run.durationMs() > budget.toMillis()) {
                log.warn("Provisioning of tenant {} took {} ms, over the {} budget (BR-SAAS-003)", req.slug(),
                        run.durationMs(), budget);
            }
            return run;
        } catch (Exception e) {
            if (s.steps.isEmpty()) {           // the TENANT step rolled back as a whole: nothing exists
                throw e instanceof RuntimeException re ? re : new IllegalStateException(e);
            }
            return rollback(s, step, e);
        }
    }

    private Run rollback(Saga s, String failedStep, Exception cause) {
        String error = failedStep + ": " + cause.getClass().getSimpleName() + ": " + cause.getMessage();
        log.error("Provisioning of tenant {} failed at {}; rolling back", s.req.slug(), failedStep, cause);
        s.steps.add(new StepView(failedStep, "FAILED", Instant.now(), Instant.now(), Map.of(), error));
        List<String> problems = new ArrayList<>();
        TenantBootstrap core = bootstrap.getIfAvailable();
        if (s.ownerAccount != null && core != null) {
            compensate(problems, "OWNER_ACCOUNT", () -> s.inTenant(() -> {
                core.discardOwnerAccount(s.ownerAccount);
                return null;
            }));
        }
        if (s.legalEntityId != null && core != null) {
            compensate(problems, "LEGAL_ENTITY", () -> s.inTenant(() -> {
                core.discardFirstLegalEntity(s.legalEntityId);
                return null;
            }));
        }
        if (s.ownerIdentity != null) {
            compensate(problems, "IDENTITY_USER", () -> {
                identity.removeUser(s.realm, s.ownerIdentity);
                return null;
            });
        }
        if (s.organizationId != null) {
            compensate(problems, "IDENTITY_ORGANIZATION", () -> {
                identity.deleteOrganization(s.realm, s.organizationId);
                return null;
            });
        }
        boolean realmGone = s.realm == null || !s.realmCreated;
        if (s.realmCreated) {
            realmGone = compensate(problems, "IDENTITY_REALM", () -> {
                identity.deleteRealm(s.realm);
                return null;
            });
        }
        boolean clearRealm = s.realm != null && realmGone;
        compensate(problems, "TENANT", () -> inPlatform(() -> {
            for (var sub : commercialStore.subscriptions(s.tenantId, true)) {
                commercialStore.endSubscription(s.tenantId, sub.id(), sub.startDate(), true, s.operator);
            }
            store.setPlacementState(s.tenantId, "RETIRED");
            String slug = store.tenant(s.tenantId).orElseThrow().slug();
            lifecycle.transition(s.tenantId, new Status(TenantLifecycle.TERMINATED, null),
                    "Provisioning run " + s.runId + " rolled back after " + failedStep, false);
            store.retireSlug(s.tenantId, slug);
            if (clearRealm) {               // a realm still in Keycloak keeps its name reserved
                store.clearIdentityRealm(s.tenantId);
            }
            return null;
        }));
        String status = problems.isEmpty() ? "ROLLED_BACK" : "ROLLBACK_FAILED";
        String detail = problems.isEmpty() ? error : error + " | compensation failed: " + String.join(", ", problems);
        s.record(status, detail, true);
        try {
            inPlatform(() -> {
                store.platformAudit(s.operator, s.tenantId, "TENANT_PROVISIONING_FAILED", json.writeValueAsString(
                        Map.of("runId", s.runId, "step", failedStep, "status", status)));
                return null;
            });
        } catch (RuntimeException e) {
            log.error("Could not write the platform audit of the failed provisioning {}", s.runId, e);
        }
        log.error("OPERATOR ALERT: provisioning run {} of tenant {} {}", s.runId, s.req.slug(), status);
        return inPlatform(() -> store.run(s.runId)).orElseThrow();
    }

    private static boolean compensate(List<String> problems, String what, Callable<?> op) {
        try {
            op.call();
            return true;
        } catch (Exception e) {
            log.error("Provisioning compensation {} failed", what, e);
            problems.add(what);
            return false;
        }
    }

    private void tenantStep(Saga s) {
        ProvisionTenant req = s.req;
        if (store.slugTaken(req.slug())) {
            throw ApiException.conflict("slug-taken", "The slug " + req.slug() + " is already used");
        }
        if (s.realm != null && store.identityRealmTaken(s.realm)) {
            throw ApiException.conflict("realm-taken", "The identity realm " + s.realm + " is still held by a"
                    + " rolled-back tenant; delete that realm in Keycloak first");
        }
        String locale = req.locale() == null ? "vi-VN" : req.locale();
        String tz = req.timeZone() == null ? "Asia/Ho_Chi_Minh" : req.timeZone();
        store.insertTenant(s.tenantId, req.slug(), req.name().strip(), req.tierOrDefault(), s.realm, locale, tz,
                s.operator);
        lifecycle.created(s.tenantId, "Provisioning run " + s.runId + " started");
        store.insertRun(s.tenantId, s.runId, json.writeValueAsString(req), s.operator);
        store.insertPlacement(s.tenantId, cluster(req), req.tierOrDefault());
        store.insertSettings(s.tenantId, locale, tz, s.operator);
        BillingPartyInput bp = req.billingParty();
        billingParties.create(s.tenantId, new BillingParty(null, bp.buyerTaxCode(), bp.buyerName(),
                bp.buyerAddress(), bp.einvoiceEmail(), bp.einvoiceReceiver(), true, 0, List.of()));
        SubscriptionInput sub = req.subscription();
        commercial.assign(s.tenantId, new AssignSubscription(sub.planVersionId(), sub.billingCycle(),
                sub.startDate(), sub.endDate(), sub.committedSeats(), req.trial()));
        for (ModuleInput m : sub.modules() == null ? List.<ModuleInput>of() : sub.modules()) {
            if (!"core".equals(m.code()) || sub.modules().size() == 1) {
                commercial.addModule(s.tenantId, new AddModule(m.code(), sub.startDate(), null, m.priceOverride(),
                        null, m.committedSeats()));
            }
        }
    }

    private String cluster(ProvisionTenant req) {
        return req.clusterId() == null || req.clusterId().isBlank() ? clusterId : req.clusterId().strip();
    }

    private static List<String> modules(ProvisionTenant req) {
        List<String> m = new ArrayList<>(List.of("core"));
        if (req.subscription().modules() != null) {
            req.subscription().modules().stream().map(ModuleInput::code).filter(c -> !m.contains(c)).forEach(m::add);
        }
        return m;
    }

    private static String ownerLocale(ProvisionTenant req) {
        String l = req.owner().locale() != null ? req.owner().locale() : req.locale();
        return l == null ? "vi-VN" : l;
    }

    private static void validate(ProvisionTenant req) {
        if (req == null || req.slug() == null || !SLUG.matcher(req.slug()).matches()) {
            throw ApiException.unprocessable("invalid-slug", "slug: 3-42 characters a-z, 0-9 and '-'");
        }
        if (req.name() == null || req.name().isBlank()) {
            throw ApiException.unprocessable("invalid-tenant", "name is required");
        }
        if (req.tier() != null && !req.tier().isBlank() && !List.of(SHARED, DEDICATED).contains(req.tier())) {
            throw ApiException.unprocessable("invalid-tenant", "tier is SHARED or DEDICATED");
        }
        if (req.clusterId() != null && !req.clusterId().isBlank()
                && !req.clusterId().strip().matches("^[a-z0-9][a-z0-9-]{1,62}$")) {
            throw ApiException.unprocessable("invalid-tenant", "clusterId: a-z, 0-9 and '-'");
        }
        if (req.locale() != null && !List.of("vi-VN", "en-US").contains(req.locale())) {
            throw ApiException.unprocessable("invalid-tenant", "locale is vi-VN or en-US");
        }
        if (req.timeZone() != null) {
            TenantSettingsService.checkZone(req.timeZone());
        }
        if (req.billingParty() == null) {
            throw ApiException.unprocessable("invalid-tenant", "billingParty is required");
        }
        BillingPartyService.check(req.billingParty().buyerTaxCode(), req.billingParty().buyerName(),
                req.billingParty().buyerAddress(), req.billingParty().einvoiceEmail());
        LegalEntityInput le = req.legalEntity();
        if (le == null || le.code() == null || le.code().isBlank() || le.legalNameVi() == null
                || le.legalNameVi().isBlank() || le.taxCode() == null) {
            throw ApiException.unprocessable("invalid-tenant", "legalEntity code, legalNameVi and taxCode are required");
        }
        SubscriptionInput sub = req.subscription();
        if (sub == null || sub.planVersionId() == null || sub.startDate() == null) {
            throw ApiException.unprocessable("invalid-tenant", "subscription planVersionId and startDate are required");
        }
        OwnerInput o = req.owner();
        if (o == null || o.email() == null || !EMAIL.matcher(o.email().strip()).matches() || o.fullName() == null
                || o.fullName().isBlank()) {
            throw ApiException.unprocessable("invalid-tenant", "owner email and fullName are required");
        }
    }

    private static <T> T inPlatformStatic(TransactionTemplate tx, Callable<T> op) {
        return tx.execute(st -> {
            try {
                return op.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private <T> T inPlatform(Callable<T> op) {
        return inPlatformStatic(tx, op);
    }
}
