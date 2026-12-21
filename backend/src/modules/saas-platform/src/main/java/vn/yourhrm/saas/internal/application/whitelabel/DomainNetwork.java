package vn.yourhrm.saas.internal.application.whitelabel;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * What the white-label checks need from the network (BR-SAAS-029/030): public DNS records and the TLS certificate the
 * edge serves for a host name. {@code yhrm.saas.white-label.network}: {@code live} (default, JNDI DNS + a TLS
 * handshake) or {@code in-memory} (tests and dev).
 */
public interface DomainNetwork {

    /** TXT record values of {@code name} (each value's strings joined), empty when none or unresolvable. */
    List<String> txt(String name);

    /** CNAME targets of {@code name}, lower case without the trailing dot, empty when none. */
    List<String> cname(String name);

    /**
     * Expiry of the certificate served for {@code hostname} on port 443, when the handshake succeeds with that host
     * name and the certificate chains to a trusted root; empty otherwise (none yet, self-signed, wrong name).
     */
    Optional<Instant> servedCertificateExpiry(String hostname);
}
