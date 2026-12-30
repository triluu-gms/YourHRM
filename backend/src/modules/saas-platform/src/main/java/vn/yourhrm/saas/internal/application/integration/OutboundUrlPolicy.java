package vn.yourhrm.saas.internal.application.integration;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Where YourHRM may call out to (webhooks BR-SAAS-058, connectors BR-SAAS-068; D-dev4-08 as decided by PM on
 * 2026-12-16): {@code https} only, no credentials in the URL, and never a loopback, private, link-local (cloud
 * metadata {@code 169.254.169.254}), multicast, unspecified, IPv6 unique-local / link-local / NAT64 address or one of
 * the configured cluster ranges ({@code yhrm.saas.outbound.blocked-cidrs}, e.g. the Kubernetes pod and service
 * CIDRs). Checked when the URL is saved and again on every call: {@link #resolveChecked} resolves the name once,
 * checks every address, and the caller connects to exactly those addresses (no second lookup, so no DNS rebinding).
 * {@code yhrm.saas.webhooks.allow-insecure=true} (dev / tests only) also allows {@code http} and local addresses;
 * the application refuses to start with it under a production profile.
 */
@Component
public class OutboundUrlPolicy {

    /** Name resolution, replaceable in tests (DNS rebinding). */
    @FunctionalInterface
    public interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private static final List<String> PRODUCTION_PROFILES = List.of("prod", "production");

    private final boolean allowInsecure;
    private final List<Cidr> blocked;
    private final Resolver resolver;

    @Autowired
    public OutboundUrlPolicy(@Value("${yhrm.saas.webhooks.allow-insecure:false}") boolean allowInsecure,
            @Value("${yhrm.saas.outbound.blocked-cidrs:}") List<String> blockedCidrs, Environment env) {
        this(allowInsecure, blockedCidrs, InetAddress::getAllByName);
        if (allowInsecure && Arrays.stream(env.getActiveProfiles())
                .anyMatch(p -> PRODUCTION_PROFILES.contains(p.toLowerCase(Locale.ROOT)))) {
            throw new IllegalStateException(
                    "yhrm.saas.webhooks.allow-insecure must not be enabled under a production profile (D-dev4-08)");
        }
    }

    public OutboundUrlPolicy(boolean allowInsecure) {
        this(allowInsecure, List.of(), InetAddress::getAllByName);
    }

    public OutboundUrlPolicy(boolean allowInsecure, List<String> blockedCidrs, Resolver resolver) {
        this.allowInsecure = allowInsecure;
        List<Cidr> cidrs = new ArrayList<>();
        for (String c : blockedCidrs == null ? List.<String>of() : blockedCidrs) {
            if (c != null && !c.isBlank()) {
                cidrs.add(Cidr.parse(c.strip()));
            }
        }
        this.blocked = List.copyOf(cidrs);
        this.resolver = resolver;
    }

    public boolean allowInsecure() {
        return allowInsecure;
    }

    /** The normalised URL, or 422 {@code invalid-url}. */
    public String validate(String url) {
        if (url == null || url.isBlank() || url.length() > 2000) {
            throw invalid("A URL of at most 2000 characters is required");
        }
        URI uri;
        try {
            uri = URI.create(url.strip());
        } catch (IllegalArgumentException e) {
            throw invalid("The URL is not valid");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !(allowInsecure && scheme.equals("http"))) {
            throw invalid("Only https URLs are accepted");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw invalid("The URL has no host");
        }
        if (uri.getUserInfo() != null) {
            throw invalid("Credentials do not belong in the URL");
        }
        if (!allowInsecure && isLocalName(uri.getHost())) {
            throw invalid("Local and private addresses are not accepted");
        }
        return uri.toString();
    }

    /** Before a call: the host must not resolve to a refused address (unless insecure mode). */
    public void checkResolved(URI uri) throws UnknownHostException {
        resolveChecked(uri);
    }

    /**
     * Resolves the host once and returns its addresses, all of them allowed; the caller connects to these addresses
     * only. Throws when any address is refused (a name that mixes public and private answers is refused).
     */
    public List<InetAddress> resolveChecked(URI uri) throws UnknownHostException {
        String host = uri.getHost().replace("[", "").replace("]", "");
        InetAddress[] all = resolver.resolve(host);
        if (all == null || all.length == 0) {
            throw new UnknownHostException(host);
        }
        if (!allowInsecure) {
            for (InetAddress a : all) {
                if (refused(a)) {
                    throw new IllegalStateException("The host resolves to a local, private or blocked address");
                }
            }
        }
        return List.of(all);
    }

    /** Local (see {@link #isLocal}) or within a configured blocked range. */
    public boolean refused(InetAddress a) {
        return isLocal(a) || blocked.stream().anyMatch(c -> c.contains(a));
    }

    static boolean isLocalName(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        if (h.equals("localhost") || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal")
                || h.endsWith(".svc") || h.contains(".svc.cluster.local") || h.equals("metadata.google.internal")) {
            return true;
        }
        if (h.matches("^[0-9.]+$") || h.startsWith("[")) {          // a literal address: no lookup needed
            try {
                return isLocal(InetAddress.getByName(h.replace("[", "").replace("]", "")));
            } catch (UnknownHostException e) {
                return true;
            }
        }
        return false;
    }

    static boolean isLocal(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int first = b[0] & 0xff;
            int second = b[1] & 0xff;
            return first == 0 || first >= 240                                         // this network, reserved
                    || (first == 100 && second >= 64 && second <= 127)                // carrier-grade NAT
                    || (first == 192 && second == 0 && (b[2] & 0xff) == 0)            // IETF protocol assignments
                    || (first == 198 && (second == 18 || second == 19));              // benchmarking
        }
        if ((b[0] & 0xfe) == 0xfc) {                                                  // unique local fc00::/7
            return true;
        }
        if ((b[0] & 0xff) == 0xfe && (b[1] & 0xc0) == 0x80) {                         // link-local fe80::/10
            return true;
        }
        // NAT64 64:ff9b::/96 and IPv4-compatible ::a.b.c.d: judge the embedded IPv4 address
        boolean nat64 = b[0] == 0 && b[1] == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b;
        boolean compatible = true;
        for (int i = 0; i < 12; i++) {
            compatible &= b[i] == 0;
        }
        if (nat64 || compatible) {
            try {
                return isLocal(InetAddress.getByAddress(Arrays.copyOfRange(b, 12, 16)));
            } catch (UnknownHostException e) {
                return true;
            }
        }
        return false;
    }

    private static ApiException invalid(String message) {
        return ApiException.unprocessable("invalid-url", message, Map.of("field", "url"));
    }

    /** An address range {@code a.b.c.d/n} or {@code x:y::/n}. */
    record Cidr(byte[] network, int prefix) {

        static Cidr parse(String text) {
            int slash = text.indexOf('/');
            try {
                byte[] net = InetAddress.getByName(slash < 0 ? text : text.substring(0, slash)).getAddress();
                int prefix = slash < 0 ? net.length * 8 : Integer.parseInt(text.substring(slash + 1));
                if (prefix < 0 || prefix > net.length * 8) {
                    throw new IllegalArgumentException("Bad prefix in " + text);
                }
                return new Cidr(net, prefix);
            } catch (UnknownHostException | NumberFormatException e) {
                throw new IllegalArgumentException("Bad CIDR " + text, e);
            }
        }

        boolean contains(InetAddress a) {
            byte[] b = a.getAddress();
            if (b.length != network.length) {
                return false;
            }
            int full = prefix / 8;
            for (int i = 0; i < full; i++) {
                if (b[i] != network[i]) {
                    return false;
                }
            }
            int rest = prefix % 8;
            if (rest == 0) {
                return true;
            }
            int mask = (0xff << (8 - rest)) & 0xff;
            return (b[full] & mask) == (network[full] & mask);
        }
    }
}
