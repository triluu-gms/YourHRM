package vn.yourhrm.saas.internal.application.whitelabel;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The DNS / TLS checks of a sender domain and of a custom host name, and the state each check leads to. Shared by the
 * tenant's "check now" and the nightly re-check, so a domain that loses a record is caught either way.
 */
public final class DomainChecks {

    private DomainChecks() {
    }

    // ---------------------------------------------------------------------------------------------- sender domain

    public record SenderResult(boolean ownership, boolean spf, boolean dkim, String error) {
        public boolean ok() {
            return ownership && spf && dkim;
        }
    }

    public static SenderResult sender(DomainNetwork net, WhiteLabelSettings s, String domain, String token,
            String selector) {
        boolean own = owns(net, domain, token);
        boolean spf = net.txt(domain).stream().map(v -> v.toLowerCase(Locale.ROOT))
                .filter(v -> v.startsWith("v=spf1"))
                .anyMatch(v -> List.of(v.split("\\s+")).contains("include:" + s.spfInclude()));
        boolean dkim = net.cname(selector + "._domainkey." + domain).contains(s.dkimTarget());
        List<String> missing = new ArrayList<>();
        if (!own) {
            missing.add("TXT " + WhiteLabelSettings.VERIFY_LABEL + "." + domain);
        }
        if (!spf) {
            missing.add("SPF include:" + s.spfInclude() + " on " + domain);
        }
        if (!dkim) {
            missing.add("CNAME " + selector + "._domainkey." + domain + " -> " + s.dkimTarget());
        }
        return new SenderResult(own, spf, dkim, missing.isEmpty() ? null : "Missing: " + String.join("; ", missing));
    }

    /** PENDING until every record is there; a VERIFIED domain that loses one becomes FAILED (mail falls back). */
    public static String nextSenderStatus(String current, SenderResult r) {
        if (r.ok()) {
            return "VERIFIED";
        }
        return "PENDING".equals(current) ? "PENDING" : "FAILED";
    }

    // ---------------------------------------------------------------------------------------------- custom domain

    public record HostResult(boolean ownership, boolean cname, Optional<Instant> certificateExpiry, String error) {
        public boolean dnsOk() {
            return ownership && cname;
        }
    }

    public static HostResult host(DomainNetwork net, WhiteLabelSettings s, String hostname, String token) {
        boolean own = owns(net, hostname, token);
        boolean cname = net.cname(hostname).contains(s.edgeCname());
        Optional<Instant> cert = own && cname ? net.servedCertificateExpiry(hostname) : Optional.empty();
        List<String> missing = new ArrayList<>();
        if (!own) {
            missing.add("TXT " + WhiteLabelSettings.VERIFY_LABEL + "." + hostname);
        }
        if (!cname) {
            missing.add("CNAME " + hostname + " -> " + s.edgeCname());
        }
        if (own && cname && cert.isEmpty()) {
            missing.add("certificate not served yet");
        }
        return new HostResult(own, cname, cert, missing.isEmpty() ? null : "Missing: " + String.join("; ", missing));
    }

    /** New status / certificate status of a host name after a check. */
    public record HostState(String status, String certStatus, Instant certExpiresAt) {
    }

    /**
     * DNS missing: PENDING if never verified, else FAILED (the edge is no longer allowed to issue or renew). DNS fine:
     * ACTIVE when a valid certificate is served (EXPIRING within {@code cert-renew-days}), else VERIFIED with the
     * certificate PENDING (or FAILED when one had been served before).
     */
    public static HostState nextHostState(String status, String certStatus, Instant verifiedAt, HostResult r,
            WhiteLabelSettings s, Instant now) {
        if (!r.dnsOk()) {
            return new HostState(verifiedAt == null ? "PENDING" : "FAILED", certStatus, null);
        }
        if (r.certificateExpiry().isPresent()) {
            Instant exp = r.certificateExpiry().get();
            boolean expiring = exp.isBefore(now.plus(Duration.ofDays(s.certRenewDays())));
            return new HostState("ACTIVE", expiring ? "EXPIRING" : "ISSUED", exp);
        }
        boolean hadOne = "ISSUED".equals(certStatus) || "EXPIRING".equals(certStatus);
        return new HostState("VERIFIED", hadOne ? "FAILED" : "PENDING", null);
    }

    private static boolean owns(DomainNetwork net, String name, String token) {
        String expected = WhiteLabelSettings.VERIFY_PREFIX + token;
        return net.txt(WhiteLabelSettings.VERIFY_LABEL + "." + name).stream().map(String::strip)
                .anyMatch(expected::equals);
    }
}
