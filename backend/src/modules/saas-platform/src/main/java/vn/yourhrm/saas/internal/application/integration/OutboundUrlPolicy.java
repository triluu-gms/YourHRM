package vn.yourhrm.saas.internal.application.integration;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Where YourHRM may call out to (webhooks BR-SAAS-058, connectors BR-SAAS-068; D-dev4-08): {@code https} only, no
 * credentials in the URL, and never a loopback, private, link-local, multicast or unspecified address (SSRF), checked
 * when the URL is saved and again on every call (the name may resolve elsewhere later). {@code
 * yhrm.saas.webhooks.allow-insecure=true} (dev / tests only) also allows {@code http} and local addresses.
 */
@Component
public class OutboundUrlPolicy {

    private final boolean allowInsecure;

    public OutboundUrlPolicy(@Value("${yhrm.saas.webhooks.allow-insecure:false}") boolean allowInsecure) {
        this.allowInsecure = allowInsecure;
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

    /** Before a call: the host must not resolve to a local / private address (unless insecure mode). */
    public void checkResolved(URI uri) throws UnknownHostException {
        if (allowInsecure) {
            return;
        }
        for (InetAddress a : InetAddress.getAllByName(uri.getHost())) {
            if (isLocal(a)) {
                throw new IllegalStateException("The host resolves to a local or private address");
            }
        }
    }

    static boolean isLocalName(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        if (h.equals("localhost") || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal")) {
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
            return first == 0 || (first == 100 && second >= 64 && second <= 127)      // carrier-grade NAT
                    || (first == 198 && (second == 18 || second == 19));               // benchmarking
        }
        return (b[0] & 0xfe) == 0xfc;                                                  // IPv6 unique local fc00::/7
    }

    private static ApiException invalid(String message) {
        return ApiException.unprocessable("invalid-url", message, Map.of("field", "url"));
    }
}
