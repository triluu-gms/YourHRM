package vn.yourhrm.saas.internal.application.integration;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;

/**
 * The outbound check of a connector call (D-dev4-15 with D-dev4-08): the URL must pass {@link OutboundUrlPolicy}
 * (https, no local / private / cluster address), its host must be in the connector's egress allow-list
 * ({@code host} exactly or {@code *.domain} for its sub-domains), and the name is resolved once here; the connector
 * connects to exactly the returned addresses.
 */
public final class ConnectorEgress {

    /** A URL that may be called and the checked addresses to connect to. */
    public record Allowed(URI uri, List<InetAddress> addresses) {
    }

    private final List<String> allowList;
    private final OutboundUrlPolicy policy;

    public ConnectorEgress(List<String> allowList, OutboundUrlPolicy policy) {
        this.allowList = List.copyOf(allowList);
        this.policy = policy;
    }

    public Allowed allow(String url) {
        URI uri = URI.create(policy.validate(url));
        if (!allowed(uri.getHost())) {
            throw new IllegalStateException("egress-not-allowed: " + uri.getHost()
                    + " is not in the connector's egress allow-list");
        }
        try {
            return new Allowed(uri, policy.resolveChecked(uri));
        } catch (UnknownHostException e) {
            throw new IllegalStateException("Unknown host " + uri.getHost(), e);
        }
    }

    boolean allowed(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        for (String a : allowList) {
            String p = a.toLowerCase(Locale.ROOT);
            if (p.startsWith("*.") ? h.endsWith(p.substring(1)) && h.length() > p.length() - 1 : h.equals(p)) {
                return true;
            }
        }
        return false;
    }
}
