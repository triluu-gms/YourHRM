package vn.yourhrm.saas.internal.application.billing;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.mail.MailTransport;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService.GrantEntitlement;
import vn.yourhrm.saas.internal.application.tenant.ProvisioningService;
import vn.yourhrm.saas.internal.application.tenant.ProvisioningService.BillingPartyInput;
import vn.yourhrm.saas.internal.application.tenant.ProvisioningService.LegalEntityInput;
import vn.yourhrm.saas.internal.application.tenant.ProvisioningService.ModuleInput;
import vn.yourhrm.saas.internal.application.tenant.ProvisioningService.OwnerInput;
import vn.yourhrm.saas.internal.application.tenant.ProvisioningService.ProvisionTenant;
import vn.yourhrm.saas.internal.application.tenant.ProvisioningService.SubscriptionInput;
import vn.yourhrm.saas.internal.domain.billing.SignupRules;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.PlanVersionRow;
import vn.yourhrm.saas.internal.infra.billing.TrialStore;
import vn.yourhrm.saas.internal.infra.billing.TrialStore.Campaign;
import vn.yourhrm.saas.internal.infra.billing.TrialStore.Signup;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.Run;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Self-service trial sign-up (BR-SAAS-004): an anonymous visitor gives a work e-mail, phone, company and MST; the MST
 * format and check digit are verified ({@link SignupRules}); a 6-digit code (stored as a hash, 10 minutes, 5 tries)
 * goes to the e-mail. Once the code is confirmed the trial tenant is provisioned by the standard saga (≤ 2 minutes,
 * BR-SAAS-003/004) on the campaign's trial edition with its trial length and employee limit (BR-SAAS-005), and the
 * owner gets the activation e-mail. Duplicates are detected before the code is checked but never revealed to the
 * visitor (no enumeration): an MST already used by a tenant or a trial, an e-mail that already owns a tenant, or a
 * company domain that already has a trial put the sign-up into REVIEW for an operator to approve or reject. At most
 * {@code yhrm.saas.signup.max-per-day} sign-ups per e-mail or address a day.
 *
 * <p>Phone OTP needs the SMS channel (Dev4) and is not checked yet (D-dev1-15); sample data needs a module SPI
 * (D-dev1-16): the wish is recorded only.
 */
@Service
public class SignupService {

    private static final Logger log = LoggerFactory.getLogger(SignupService.class);
    private static final Duration OTP_TTL = Duration.ofMinutes(10);
    private static final int MAX_ATTEMPTS = 5;

    public record SignupInput(String email, String phone, String fullName, String companyName, String taxCode,
            String address, String campaign, Boolean sampleData, String locale) {
    }

    /** What the visitor sees: never the duplicate reason. */
    public record SignupView(UUID signupId, String status, Instant otpExpiresAt, String tenantSlug) {
    }

    public record CampaignInput(String code, String name, UUID planVersionId, Integer trialDays, Integer employeeLimit,
            Integer purgeAfterDays, Boolean isDefault, Boolean active, LocalDate validFrom, LocalDate validTo) {
    }

    private final TrialStore store;
    private final TenantStore tenants;
    private final CatalogueStore catalogue;
    private final ProvisioningService provisioning;
    private final CommercialAdminService commercial;
    private final MailTransport mail;
    private final PlatformAudit audit;
    private final BusinessClock clock;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();
    private final int maxPerDay;
    private final boolean checksum;
    private final boolean phoneOtp;
    private final SignupTextMessages texts;
    private final TrialSampleDataService samples;

    public SignupService(TrialStore store, TenantStore tenants, CatalogueStore catalogue,
            ProvisioningService provisioning, CommercialAdminService commercial, MailTransport mail,
            PlatformAudit audit, BusinessClock clock, JsonMapper json,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.saas.signup.max-per-day:5}") int maxPerDay,
            @Value("${yhrm.saas.signup.mst-checksum:true}") boolean checksum,
            @Value("${yhrm.saas.signup.phone-otp:false}") boolean phoneOtp, SignupTextMessages texts,
            TrialSampleDataService samples) {
        this.phoneOtp = phoneOtp;
        this.texts = texts;
        this.samples = samples;
        this.store = store;
        this.tenants = tenants;
        this.catalogue = catalogue;
        this.provisioning = provisioning;
        this.commercial = commercial;
        this.mail = mail;
        this.audit = audit;
        this.clock = clock;
        this.json = json;
        this.tx = new TransactionTemplate(tm);
        this.maxPerDay = maxPerDay;
        this.checksum = checksum;
    }

    // ------------------------------------------------------------------------------------------------ visitor

    /** Records the sign-up and e-mails the code. Runs in a platform context (anonymous). */
    public SignupView start(SignupInput in, String clientIp) {
        if (in == null || !SignupRules.validEmail(in.email() == null ? null : in.email().strip())
                || blank(in.fullName()) || blank(in.companyName()) || blank(in.taxCode())) {
            throw ApiException.unprocessable("invalid-signup", "email, fullName, companyName and taxCode are required");
        }
        String email = in.email().strip().toLowerCase(Locale.ROOT);
        String tax = in.taxCode().strip();
        if (!(checksum ? SignupRules.validTaxCode(tax) : SignupRules.taxCodeFormat(tax))) {
            throw ApiException.unprocessable("invalid-tax-code", "The MST " + tax + " is not a valid tax code");
        }
        if (in.phone() != null && !in.phone().strip().matches("^\\+?[0-9 .-]{9,15}$")) {
            throw ApiException.unprocessable("invalid-phone", "The phone number is not valid");
        }
        String code = String.format("%06d", random.nextInt(1_000_000));
        SignupView view = tx.execute(s -> {
            if (store.recentSignups(email, clientIp) >= maxPerDay) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "signup-rate-limited",
                        "Too many sign-ups from this e-mail or address today; try again tomorrow", Map.of());
            }
            Campaign c = campaign(in.campaign());
            String head = SignupRules.taxCodeHead(tax);
            String domain = SignupRules.domain(email);
            String reason = null;
            UUID dup = null;
            Optional<UUID> t;
            if ((t = store.tenantWithTaxCode(head)).isPresent()) {
                reason = "TAX_CODE_EXISTS";
                dup = t.get();
            } else if ((t = store.trialUsedBy(head)).isPresent()) {
                reason = "TAX_CODE_TRIAL_USED";
                dup = t.get();
            } else if ((t = store.tenantWithOwnerEmail(email)).isPresent()) {
                reason = "EMAIL_EXISTS";
                dup = t.get();
            } else if (!SignupRules.freeDomain(domain) && (t = store.tenantWithDomain(domain)).isPresent()) {
                reason = "DOMAIN_EXISTS";
                dup = t.get();
            }
            UUID id = store.insertSignup(email, in.phone() == null ? null : in.phone().strip(), in.fullName().strip(),
                    in.companyName().strip(), tax, c.code(), Boolean.TRUE.equals(in.sampleData()), reason, dup,
                    clientIp);
            Instant expires = clock.now().plus(OTP_TTL);
            store.setOtp(id, hash(id, code), expires);
            audit.record("SIGNUP_STARTED", null, Map.of("signupId", id.toString(), "campaign", c.code(),
                    "review", reason != null));
            afterCommit(() -> sendCode(email, in.fullName().strip(), code));
            return new SignupView(id, "PENDING_OTP", expires, null);
        });
        return view;
    }

    public SignupView resend(UUID signupId) {
        String code = String.format("%06d", random.nextInt(1_000_000));
        return tx.execute(s -> {
            Signup su = store.lockSignup(signupId).orElseThrow(() -> ApiException.notFound("signup", signupId));
            if (!"PENDING_OTP".equals(su.status()) && !"PENDING_PHONE_OTP".equals(su.status())) {
                throw ApiException.conflict("signup-not-pending", "The sign-up is " + su.status());
            }
            if (su.createdAt().isBefore(clock.now().minus(Duration.ofHours(24)))) {
                throw ApiException.conflict("signup-expired", "Start a new sign-up");
            }
            Instant expires = clock.now().plus(OTP_TTL);
            store.setOtp(signupId, hash(signupId, code), expires);
            if ("PENDING_PHONE_OTP".equals(su.status())) {
                afterCommit(() -> sendPhoneCode(su.phone(), code));
            } else {
                afterCommit(() -> sendCode(su.email(), su.fullName(), code));
            }
            return new SignupView(signupId, su.status(), expires, null);
        });
    }

    /** Checks the code; provisions the trial, or parks it for review when it looked like a duplicate. */
    public SignupView verify(UUID signupId, String code, String address) {
        Signup su = tx.execute(s -> {
            Signup x = store.lockSignup(signupId).orElseThrow(() -> ApiException.notFound("signup", signupId));
            if (!"PENDING_OTP".equals(x.status()) && !"PENDING_PHONE_OTP".equals(x.status())) {
                throw ApiException.conflict("signup-not-pending", "The sign-up is " + x.status());
            }
            if (x.otpAttempts() >= MAX_ATTEMPTS) {
                store.setStatus(signupId, "EXPIRED", "too many wrong codes", null, null);
                return null;
            }
            if (x.otpExpiresAt() == null || x.otpExpiresAt().isBefore(clock.now())) {
                throw new ApiException(HttpStatus.GONE, "otp-expired", "The code expired; ask for a new one", Map.of());
            }
            if (code == null || !MessageDigest.isEqual(hash(signupId, code.strip()).getBytes(StandardCharsets.UTF_8),
                    x.otpHash().getBytes(StandardCharsets.UTF_8))) {
                store.failedAttempt(signupId);
                return x.otpAttempts() + 1 >= MAX_ATTEMPTS ? null : Signup.marker("WRONG", null);
            }
            if ("PENDING_PHONE_OTP".equals(x.status())) {
                store.phoneVerified(signupId);
            } else {
                store.verified(signupId);
                if (phoneOtp && x.phone() != null && !x.phone().isBlank()) {
                    // D-dev1-15: the phone code, same mechanism as the e-mail code
                    String phoneCode = String.format("%06d", random.nextInt(1_000_000));
                    Instant expires = clock.now().plus(OTP_TTL);
                    store.phoneStep(signupId, hash(signupId, phoneCode), expires);
                    afterCommit(() -> sendPhoneCode(x.phone(), phoneCode));
                    return Signup.marker("PHONE", expires);
                }
            }
            if (x.duplicateReason() != null) {
                store.setStatus(signupId, "REVIEW", null, null, null);
                audit.record("SIGNUP_REVIEW", null, Map.of("signupId", signupId.toString(),
                        "reason", x.duplicateReason()));
            }
            return x;
        });
        if (su == null) {
            tx.executeWithoutResult(s -> store.setStatus(signupId, "EXPIRED", "too many wrong codes", null, null));
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "otp-locked",
                    "Too many wrong codes; start a new sign-up", Map.of());
        }
        if ("WRONG".equals(su.status())) {
            throw ApiException.unprocessable("invalid-otp", "The code is not correct");
        }
        if ("PHONE".equals(su.status())) {
            return new SignupView(signupId, "PENDING_PHONE_OTP", su.otpExpiresAt(), null);
        }
        if (su.duplicateReason() != null) {
            return new SignupView(signupId, "REVIEW", null, null);
        }
        return provision(su, address);
    }

    // ------------------------------------------------------------------------------------------------ operator

    public List<Signup> signups(String status, Integer limit) {
        return tx.execute(s -> store.signups(status, limit == null ? 200 : Math.min(Math.max(limit, 1), 1000)));
    }

    /** An operator lets a sign-up in REVIEW through (provisions it). */
    public SignupView approve(UUID signupId) {
        Signup su = tx.execute(s -> {
            Signup x = store.lockSignup(signupId).orElseThrow(() -> ApiException.notFound("signup", signupId));
            if (!"REVIEW".equals(x.status())) {
                throw ApiException.conflict("signup-not-in-review", "The sign-up is " + x.status());
            }
            audit.record("SIGNUP_APPROVED", null, Map.of("signupId", signupId.toString()));
            return x;
        });
        return provision(su, null);
    }

    public SignupView reject(UUID signupId, String reason) {
        if (blank(reason)) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        return tx.execute(s -> {
            Signup x = store.lockSignup(signupId).orElseThrow(() -> ApiException.notFound("signup", signupId));
            if (!"REVIEW".equals(x.status()) && !"PENDING_OTP".equals(x.status())
                    && !"PENDING_PHONE_OTP".equals(x.status())) {
                throw ApiException.conflict("signup-done", "The sign-up is " + x.status());
            }
            store.setStatus(signupId, "REJECTED", reason.strip(), null, PlatformContext.operatorId());
            audit.record("SIGNUP_REJECTED", null, Map.of("signupId", signupId.toString(), "reason", reason.strip()));
            return new SignupView(signupId, "REJECTED", null, null);
        });
    }

    public List<Campaign> campaigns() {
        return tx.execute(s -> store.campaigns());
    }

    public Campaign saveCampaign(CampaignInput in) {
        if (in == null || in.code() == null || blank(in.name()) || in.planVersionId() == null) {
            throw ApiException.unprocessable("invalid-campaign", "code, name and planVersionId are required");
        }
        String code = in.code().strip().toUpperCase(Locale.ROOT);
        if (!code.matches("^[A-Z][A-Z0-9_-]{1,30}$")) {
            throw ApiException.unprocessable("invalid-campaign", "code: A-Z, 0-9, _ and -");
        }
        int days = in.trialDays() == null ? 30 : in.trialDays();
        int purge = in.purgeAfterDays() == null ? 30 : in.purgeAfterDays();
        if (days < 1 || days > 180 || purge < 1 || purge > 365
                || (in.employeeLimit() != null && in.employeeLimit() < 1)) {
            throw ApiException.unprocessable("invalid-campaign",
                    "trialDays 1..180, purgeAfterDays 1..365, employeeLimit positive");
        }
        return tx.execute(s -> {
            PlanVersionRow pv = catalogue.version(in.planVersionId()).filter(v -> "PUBLISHED".equals(v.status()))
                    .orElseThrow(() -> ApiException.unprocessable("invalid-campaign",
                            "The trial edition must be a published plan version"));
            store.upsertCampaign(new Campaign(null, code, in.name().strip(), pv.id(), days, in.employeeLimit(), purge,
                    Boolean.TRUE.equals(in.isDefault()), in.active() == null || in.active(),
                    in.validFrom() == null ? clock.today() : in.validFrom(), in.validTo()),
                    PlatformContext.operatorId());
            audit.record("TRIAL_CAMPAIGN_SAVED", null, Map.of("code", code));
            return store.campaign(code).orElseThrow();
        });
    }

    // ------------------------------------------------------------------------------------------------ provisioning

    private SignupView provision(Signup su, String address) {
        Campaign c = tx.execute(s -> campaign(su.campaignCode()));
        PlanVersionRow pv = tx.execute(s -> catalogue.version(c.planVersionId()).orElseThrow());
        LocalDate start = clock.today();
        LocalDate last = start.plusDays(c.trialDays() - 1L);
        List<ModuleInput> modules = new ArrayList<>();
        json.readTree(pv.modules()).forEach(m -> modules.add(new ModuleInput(m.asString(), null, null)));
        String slug = slug(su.companyName());
        ProvisionTenant req = new ProvisionTenant(slug, su.companyName(), true, "vi-VN", "Asia/Ho_Chi_Minh",
                new BillingPartyInput(su.taxCode(), su.companyName(), blank(address) ? "Chưa cập nhật" : address.strip(),
                        su.email(), su.fullName()),
                new LegalEntityInput("LE01", su.companyName(), null, su.taxCode(), null,
                        blank(address) ? null : address.strip()),
                new SubscriptionInput(pv.id(), "MONTHLY", start, last, null, modules),
                new OwnerInput(su.email(), su.fullName(), "vi-VN"), null, null);
        Run run;
        try {
            run = provisioning.provision(req);
        } catch (RuntimeException e) {
            log.warn("Trial provisioning of sign-up {} failed", su.id(), e);
            tx.executeWithoutResult(s -> store.setStatus(su.id(), "FAILED", e.getMessage(), null, null));
            throw new ApiException(HttpStatus.BAD_GATEWAY, "trial-provisioning-failed",
                    "The trial could not be created; our team was alerted", Map.of());
        }
        if (!"SUCCEEDED".equals(run.status())) {
            tx.executeWithoutResult(s -> store.setStatus(su.id(), "FAILED", run.error(), null, null));
            throw new ApiException(HttpStatus.BAD_GATEWAY, "trial-provisioning-failed",
                    "The trial could not be created; our team was alerted", Map.of());
        }
        UUID tenantId = run.tenantId();
        tx.executeWithoutResult(s -> {
            store.setStatus(su.id(), "PROVISIONED", null, tenantId, PlatformContext.operatorId());
            store.insertTrialTenant(tenantId, c.code(), su.id(), last);
            if (c.employeeLimit() != null) {
                commercial.grant(tenantId, new GrantEntitlement("limit.employees", null, true,
                        BigDecimal.valueOf(c.employeeLimit()), "TRIAL", start, last.plusDays(1)));
            }
            audit.record("TRIAL_SIGNUP_PROVISIONED", tenantId, Map.of("signupId", su.id().toString(),
                    "campaign", c.code(), "trialEndsOn", last.toString()));
        });
        if (su.sampleData()) {
            samples.loadInBackground(tenantId);   // D-dev1-16: never blocks nor rolls back the trial
        }
        return new SignupView(su.id(), "PROVISIONED", null, slug);
    }

    private String slug(String company) {
        String base = SignupRules.slugBase(company);
        for (int i = 0; i < 5; i++) {
            String candidate = base + "-" + Integer.toString(random.nextInt(36 * 36 * 36 * 36), 36);
            if (Boolean.FALSE.equals(tx.execute(s -> tenants.slugTaken(candidate)))) {
                return candidate;
            }
        }
        return "trial-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private Campaign campaign(String code) {
        LocalDate today = clock.today();
        Optional<Campaign> c = blank(code) ? store.defaultCampaign()
                : store.campaign(code.strip().toUpperCase(Locale.ROOT));
        return c.filter(Campaign::active)
                .filter(x -> !x.validFrom().isAfter(today) && (x.validTo() == null || x.validTo().isAfter(today)))
                .or(store::defaultCampaign)
                .orElseThrow(() -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "signup-closed",
                        "Self-service trials are not open", Map.of()));
    }

    private void sendCode(String email, String name, String code) {
        try {
            mail.send(new MailTransport.OutgoingMail("YourHRM", null, email,
                    "Mã xác minh YourHRM: " + code + " / Your YourHRM verification code",
                    """
                            Xin chào %s,

                            Mã xác minh đăng ký dùng thử YourHRM của bạn là %s (hiệu lực 10 phút).
                            Nếu bạn không đăng ký, hãy bỏ qua e-mail này.

                            Your YourHRM trial verification code is %s (valid for 10 minutes).
                            """.formatted(name, code, code), false, null, null, null));
        } catch (RuntimeException e) {
            log.warn("The sign-up code e-mail could not be sent: {}", e.toString());
        }
    }

    private void sendPhoneCode(String phone, String code) {
        try {
            texts.send(phone, "YourHRM: ma xac minh dang ky dung thu " + code + " (10 phut). Khong chia se ma nay.");
        } catch (RuntimeException e) {
            log.warn("The sign-up phone code could not be sent: {}", e.toString());
        }
    }

    static String hash(UUID id, String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((id + ":" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
