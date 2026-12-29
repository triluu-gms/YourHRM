package vn.yourhrm.saas.internal.application.whitelabel;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.application.whitelabel.DomainChecks.HostResult;
import vn.yourhrm.saas.internal.application.whitelabel.DomainChecks.HostState;
import vn.yourhrm.saas.internal.application.whitelabel.DomainChecks.SenderResult;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelStore;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelStore.Branding;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelStore.CustomDomain;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelStore.Logo;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelStore.SenderDomain;
import vn.yourhrm.shared.common.audit.TenantAuditTrail;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * White-label (BR-SAAS-029) and custom domain (BR-SAAS-030) of the bound tenant, add-ons {@code addon.white_label} /
 * {@code addon.custom_domain} (the write endpoints are {@code @Entitled}; reads tell whether the add-on is on).
 * <ul>
 *   <li>Branding: product name, primary colour (contrast ≥ 3:1 with white text, the colour of primary buttons) and a
 *       PNG / JPEG / WebP logo ≤ 256 KiB recognised by its bytes (never SVG). Applied in the web shell, on the sign-in
 *       page of the tenant's host, and as the default sender name of system e-mail; only while the add-on is on: an
 *       ended add-on falls back to the YourHRM look, the stored values are kept.</li>
 *   <li>Sender domain: system e-mail goes out From {@code <local>@<domain>} only once the ownership TXT, the SPF include
 *       of the relay and the DKIM selector CNAME are all found; a verified domain that loses a record (nightly
 *       re-check) becomes FAILED and mail falls back to the platform address.</li>
 *   <li>Custom domain: ownership TXT + CNAME to the edge → VERIFIED, the edge may then obtain the certificate (it asks
 *       {@code /api/v1/public/edge/domain-check}); a served, trusted certificate → ACTIVE. One per tenant.</li>
 * </ul>
 * Every change is in the tenant's audit trail ({@code WHITE_LABEL_CHANGED}).
 */
@Service
public class WhiteLabelService {

    public static final int MAX_LOGO_BYTES = 262_144;
    private static final BigDecimal MIN_CONTRAST = BigDecimal.valueOf(3);

    private static final Pattern HOST = Pattern.compile("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$");
    private static final Pattern LOCAL = Pattern.compile("^[a-z0-9]([a-z0-9._-]{0,62}[a-z0-9])?$");
    private static final Pattern COLOR = Pattern.compile("^#[0-9a-f]{6}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    public record BrandingRequest(String productName, String primaryColor) {
    }

    public record SenderDomainRequest(String domain, String localPart) {
    }

    public record CustomDomainRequest(String hostname) {
    }

    /** One DNS record the tenant must create. */
    public record DnsRecord(String type, String name, String value, boolean found) {
    }

    public record BrandingView(String productName, String primaryColor, boolean hasLogo, String logoVersion,
            int version, Instant updatedAt) {
    }

    /** What the shell and the sign-in page apply: null fields = the YourHRM default. */
    public record EffectiveBranding(String productName, String primaryColor, String logoVersion) {
        public static final EffectiveBranding DEFAULT = new EffectiveBranding(null, null, null);
    }

    public record SenderDomainView(String domain, String localPart, String fromAddress, String status,
            Instant lastCheckedAt, String lastError, Instant verifiedAt, List<DnsRecord> records) {
    }

    public record CustomDomainView(String hostname, String status, String certStatus, Instant certExpiresAt,
            Instant lastCheckedAt, String lastError, Instant verifiedAt, Instant activatedAt, String url,
            List<DnsRecord> records) {
    }

    /**
     * @param whiteLabel   access to {@code addon.white_label} (ENABLED / READ_ONLY / NONE)
     * @param customDomain access to {@code addon.custom_domain}
     * @param defaultHost  {@code <slug>.<base domain>}
     */
    public record SettingsView(String whiteLabel, String customDomain, String defaultHost, BrandingView branding,
            SenderDomainView senderDomain, CustomDomainView customDomainSettings) {
    }

    private final WhiteLabelStore store;
    private final WhiteLabelSettings settings;
    private final DomainNetwork network;
    private final ObjectProvider<Entitlements> entitlements;
    private final ObjectProvider<TenantAuditTrail> audit;

    public WhiteLabelService(WhiteLabelStore store, WhiteLabelSettings settings, DomainNetwork network,
            ObjectProvider<Entitlements> entitlements, ObjectProvider<TenantAuditTrail> audit) {
        this.store = store;
        this.settings = settings;
        this.network = network;
        this.entitlements = entitlements;
        this.audit = audit;
    }

    // ---------------------------------------------------------------------------------------------- reads

    @SaasTransactional(readOnly = true)
    public SettingsView settings() {
        UUID tenant = tenant();
        return new SettingsView(access(WhiteLabelSettings.WHITE_LABEL).name(),
                access(WhiteLabelSettings.CUSTOM_DOMAIN).name(), store.slug(tenant).map(slug -> slug + "." + settings.baseDomain()).orElse(null),
                store.branding(tenant).map(WhiteLabelService::view).orElse(null),
                store.senderDomain(tenant).map(this::view).orElse(null),
                store.customDomain(tenant).map(this::view).orElse(null));
    }

    /** The branding the bound tenant's users see (default while the add-on is off). */
    @SaasTransactional(readOnly = true)
    public EffectiveBranding effective() {
        if (!enabled(WhiteLabelSettings.WHITE_LABEL)) {
            return EffectiveBranding.DEFAULT;
        }
        return store.branding(tenant())
                .map(b -> new EffectiveBranding(b.productName(), b.primaryColor(), b.hasLogo() ? b.logoSha256() : null))
                .orElse(EffectiveBranding.DEFAULT);
    }

    /** The logo while the add-on is on. */
    @SaasTransactional(readOnly = true)
    public Optional<Logo> logo() {
        return enabled(WhiteLabelSettings.WHITE_LABEL) ? store.logo(tenant()) : Optional.empty();
    }

    /**
     * For system e-mail of the bound tenant (inside the mail worker's transaction): the From address of a VERIFIED
     * sender domain and the product name, while the add-on is on.
     */
    public Optional<String> verifiedFromAddress() {
        if (!enabled(WhiteLabelSettings.WHITE_LABEL)) {
            return Optional.empty();
        }
        return store.senderDomain(tenant()).filter(d -> "VERIFIED".equals(d.status()))
                .map(d -> d.localPart() + "@" + d.domain());
    }

    public Optional<String> productName() {
        if (!enabled(WhiteLabelSettings.WHITE_LABEL)) {
            return Optional.empty();
        }
        return store.branding(tenant()).map(Branding::productName);
    }

    // ---------------------------------------------------------------------------------------------- branding

    @SaasTransactional
    public SettingsView saveBranding(BrandingRequest r) {
        String name = r == null || r.productName() == null || r.productName().isBlank() ? null
                : r.productName().strip();
        if (name != null && (name.length() > 60 || name.matches(".*[<>\"\\r\\n].*"))) {
            throw ApiException.unprocessable("invalid-product-name",
                    "The product name is 1..60 characters without < > \" or line breaks");
        }
        String color = r == null || r.primaryColor() == null || r.primaryColor().isBlank() ? null
                : r.primaryColor().strip().toLowerCase(Locale.ROOT);
        if (color != null) {
            if (!COLOR.matcher(color).matches()) {
                throw ApiException.unprocessable("invalid-brand-color", "The colour is #rrggbb");
            }
            BigDecimal contrast = contrastWithWhite(color);
            if (contrast.compareTo(MIN_CONTRAST) < 0) {
                throw ApiException.unprocessable("brand-color-low-contrast",
                        "White text on this colour is hard to read (contrast " + contrast + ":1, at least 3:1)",
                        Map.of("contrast", contrast));
            }
        }
        store.saveBranding(tenant(), name, color, user());
        audit("BRANDING", Map.of("productName", name == null ? "" : name, "primaryColor", color == null ? "" : color));
        return settings();
    }

    @SaasTransactional
    public SettingsView setLogo(byte[] content) {
        if (content == null || content.length == 0) {
            throw ApiException.unprocessable("logo-empty", "No image sent");
        }
        if (content.length > MAX_LOGO_BYTES) {
            throw ApiException.unprocessable("logo-too-large", "The logo is at most 256 KiB",
                    Map.of("maxBytes", MAX_LOGO_BYTES));
        }
        String type = imageType(content);
        if (type == null) {
            throw ApiException.unprocessable("logo-unsupported-type", "The logo must be a PNG, JPEG or WebP image");
        }
        String sha = sha256(content);
        store.saveLogo(tenant(), content, type, sha, user());
        audit("LOGO", Map.of("mediaType", type, "sha256", sha, "bytes", String.valueOf(content.length)));
        return settings();
    }

    @SaasTransactional
    public SettingsView removeLogo() {
        if (store.removeLogo(tenant(), user())) {
            audit("LOGO_REMOVED", Map.of());
        }
        return settings();
    }

    /** Back to the YourHRM look (name, colour and logo removed). */
    @SaasTransactional
    public SettingsView resetBranding() {
        if (store.deleteBranding(tenant())) {
            audit("BRANDING_RESET", Map.of());
        }
        return settings();
    }

    // ---------------------------------------------------------------------------------------------- sender domain

    @SaasTransactional
    public SettingsView setSenderDomain(SenderDomainRequest r) {
        String domain = r == null ? null : WhiteLabelSettings.host(r.domain());
        checkName(domain, "invalid-sender-domain");
        String local = r.localPart() == null || r.localPart().isBlank() ? "no-reply"
                : r.localPart().strip().toLowerCase(Locale.ROOT);
        if (!LOCAL.matcher(local).matches()) {
            throw ApiException.unprocessable("invalid-sender-local-part",
                    "The mailbox name is letters, digits, dot, dash or underscore");
        }
        try {
            store.replaceSenderDomain(tenant(), domain, local, token(), settings.dkimSelector(), user());
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("sender-domain-taken", "This domain is used by another tenant");
        }
        audit("SENDER_DOMAIN", Map.of("domain", domain, "localPart", local));
        return settings();
    }

    @SaasTransactional
    public SettingsView checkSenderDomain() {
        UUID tenant = tenant();
        SenderDomain d = store.senderDomain(tenant)
                .orElseThrow(() -> ApiException.notFound("sender domain", tenant));
        SenderResult r = DomainChecks.sender(network, settings, d.domain(), d.token(), d.selector());
        String next = DomainChecks.nextSenderStatus(d.status(), r);
        store.senderChecked(tenant, d.id(), next, r.ownership(), r.spf(), r.dkim(), r.error());
        if (!next.equals(d.status())) {
            audit("SENDER_DOMAIN_" + next, Map.of("domain", d.domain()));
        }
        return settings();
    }

    @SaasTransactional
    public SettingsView removeSenderDomain() {
        if (store.deleteSenderDomain(tenant())) {
            audit("SENDER_DOMAIN_REMOVED", Map.of());
        }
        return settings();
    }

    // ---------------------------------------------------------------------------------------------- custom domain

    @SaasTransactional
    public SettingsView setCustomDomain(CustomDomainRequest r) {
        String host = r == null ? null : WhiteLabelSettings.host(r.hostname());
        checkName(host, "invalid-custom-domain");
        if (host.split("\\.").length < 3) {
            throw ApiException.unprocessable("custom-domain-apex",
                    "Use a sub-domain such as hr.company.vn: a CNAME cannot be set on the domain itself");
        }
        try {
            store.replaceCustomDomain(tenant(), host, token(), user());
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("custom-domain-taken", "This host name is used by another tenant");
        }
        audit("CUSTOM_DOMAIN", Map.of("hostname", host));
        return settings();
    }

    @SaasTransactional
    public SettingsView checkCustomDomain() {
        UUID tenant = tenant();
        CustomDomain d = store.customDomain(tenant)
                .orElseThrow(() -> ApiException.notFound("custom domain", tenant));
        HostResult r = DomainChecks.host(network, settings, d.hostname(), d.token());
        HostState next = DomainChecks.nextHostState(d.status(), d.certStatus(), d.verifiedAt(), r, settings,
                Instant.now());
        store.hostChecked(tenant, d.id(), next.status(), next.certStatus(), next.certExpiresAt(), r.error());
        if (!next.status().equals(d.status())) {
            audit("CUSTOM_DOMAIN_" + next.status(), Map.of("hostname", d.hostname()));
        }
        return settings();
    }

    @SaasTransactional
    public SettingsView removeCustomDomain() {
        if (store.deleteCustomDomain(tenant())) {
            audit("CUSTOM_DOMAIN_REMOVED", Map.of());
        }
        return settings();
    }

    // ---------------------------------------------------------------------------------------------- helpers

    private void checkName(String name, String code) {
        if (name == null || name.length() > 253 || !HOST.matcher(name).matches()) {
            throw ApiException.unprocessable(code, "Not a valid domain name");
        }
        String base = settings.baseDomain();
        if (name.equals(base) || name.endsWith("." + base)) {
            throw ApiException.unprocessable("domain-of-the-platform", "A domain of the platform cannot be used");
        }
    }

    private static BrandingView view(Branding b) {
        return new BrandingView(b.productName(), b.primaryColor(), b.hasLogo(), b.logoSha256(), b.version(),
                b.updatedAt());
    }

    private SenderDomainView view(SenderDomain d) {
        List<DnsRecord> records = new ArrayList<>();
        records.add(new DnsRecord("TXT", WhiteLabelSettings.VERIFY_LABEL + "." + d.domain(),
                WhiteLabelSettings.VERIFY_PREFIX + d.token(), d.ownershipOk()));
        records.add(new DnsRecord("TXT", d.domain(), "v=spf1 include:" + settings.spfInclude() + " ~all",
                d.spfOk()));
        records.add(new DnsRecord("CNAME", d.selector() + "._domainkey." + d.domain(), settings.dkimTarget(),
                d.dkimOk()));
        return new SenderDomainView(d.domain(), d.localPart(), d.localPart() + "@" + d.domain(), d.status(),
                d.lastCheckedAt(), d.lastError(), d.verifiedAt(), records);
    }

    private CustomDomainView view(CustomDomain d) {
        boolean dnsOk = d.verifiedAt() != null && !"FAILED".equals(d.status());
        List<DnsRecord> records = List.of(
                new DnsRecord("TXT", WhiteLabelSettings.VERIFY_LABEL + "." + d.hostname(),
                        WhiteLabelSettings.VERIFY_PREFIX + d.token(), dnsOk),
                new DnsRecord("CNAME", d.hostname(), settings.edgeCname(), dnsOk));
        return new CustomDomainView(d.hostname(), d.status(), d.certStatus(), d.certExpiresAt(), d.lastCheckedAt(),
                d.lastError(), d.verifiedAt(), d.activatedAt(), "https://" + d.hostname(), records);
    }

    private Entitlements.Access access(String key) {
        Entitlements e = entitlements.getIfAvailable();
        return e == null ? Entitlements.Access.ENABLED : e.access(key, null);
    }

    private boolean enabled(String key) {
        return access(key) == Entitlements.Access.ENABLED;
    }

    private void audit(String change, Map<String, String> details) {
        TenantAuditTrail trail = audit.getIfAvailable();
        if (trail != null) {
            Map<String, String> d = new LinkedHashMap<>(details);
            d.put("change", change);
            trail.append(tenant(), null, null, "WHITE_LABEL_CHANGED", "white_label", null, d);
        }
    }

    /**
     * Linear-light value of each sRGB channel byte × 10⁶ (WCAG 2 relative luminance), so the contrast check needs no
     * floating point (the module's money rule applies to the whole package).
     */
    private static final int[] LINEAR = {
            0, 304, 607, 911, 1214, 1518, 1821, 2125, 2428, 2732, 3035, 3347,
            3677, 4025, 4391, 4777, 5182, 5605, 6049, 6512, 6995, 7499, 8023, 8568,
            9134, 9721, 10330, 10960, 11612, 12286, 12983, 13702, 14444, 15209, 15996, 16807,
            17642, 18500, 19382, 20289, 21219, 22174, 23153, 24158, 25187, 26241, 27321, 28426,
            29557, 30713, 31896, 33105, 34340, 35601, 36889, 38204, 39546, 40915, 42311, 43735,
            45186, 46665, 48172, 49707, 51269, 52861, 54480, 56128, 57805, 59511, 61246, 63010,
            64803, 66626, 68478, 70360, 72272, 74214, 76185, 78187, 80220, 82283, 84376, 86500,
            88656, 90842, 93059, 95307, 97587, 99899, 102242, 104616, 107023, 109462, 111932, 114435,
            116971, 119538, 122139, 124772, 127438, 130136, 132868, 135633, 138432, 141263, 144128, 147027,
            149960, 152926, 155926, 158961, 162029, 165132, 168269, 171441, 174647, 177888, 181164, 184475,
            187821, 191202, 194618, 198069, 201556, 205079, 208637, 212231, 215861, 219526, 223228, 226966,
            230740, 234551, 238398, 242281, 246201, 250158, 254152, 258183, 262251, 266356, 270498, 274677,
            278894, 283149, 287441, 291771, 296138, 300544, 304987, 309469, 313989, 318547, 323143, 327778,
            332452, 337164, 341914, 346704, 351533, 356400, 361307, 366253, 371238, 376262, 381326, 386429,
            391572, 396755, 401978, 407240, 412543, 417885, 423268, 428690, 434154, 439657, 445201, 450786,
            456411, 462077, 467784, 473531, 479320, 485150, 491021, 496933, 502886, 508881, 514918, 520996,
            527115, 533276, 539479, 545724, 552011, 558340, 564712, 571125, 577580, 584078, 590619, 597202,
            603827, 610496, 617207, 623960, 630757, 637597, 644480, 651406, 658375, 665387, 672443, 679542,
            686685, 693872, 701102, 708376, 715694, 723055, 730461, 737910, 745404, 752942, 760525, 768151,
            775822, 783538, 791298, 799103, 806952, 814847, 822786, 830770, 838799, 846873, 854993, 863157,
            871367, 879622, 887923, 896269, 904661, 913099, 921582, 930111, 938686, 947307, 955973, 964686,
            973445, 982251, 991102, 1000000
    };

    /** WCAG contrast ratio of white text on {@code #rrggbb}: 1.05 / (L + 0.05), two decimals. */
    static BigDecimal contrastWithWhite(String color) {
        long l = (2126L * LINEAR[hex(color, 1)] + 7152L * LINEAR[hex(color, 3)] + 722L * LINEAR[hex(color, 5)])
                / 10_000L;
        return BigDecimal.valueOf(1_050_000L).divide(BigDecimal.valueOf(l + 50_000L), 2, RoundingMode.DOWN);
    }

    private static int hex(String color, int at) {
        return Integer.parseInt(color.substring(at, at + 2), 16);
    }

    /** The media type from the file's own bytes (the client's Content-Type is not trusted). */
    static String imageType(byte[] b) {
        if (b.length >= 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G' && b[4] == 0x0d
                && b[5] == 0x0a && b[6] == 0x1a && b[7] == 0x0a) {
            return "image/png";
        }
        if (b.length >= 3 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff) {
            return "image/jpeg";
        }
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E'
                && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String token() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
