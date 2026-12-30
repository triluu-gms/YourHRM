package vn.yourhrm.saas.internal.infra.whitelabel;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.whitelabel.DomainNetwork;

/** DNS records and served certificates set by hand ({@code yhrm.saas.white-label.network=in-memory}: tests, dev). */
@Component
@ConditionalOnProperty(name = "yhrm.saas.white-label.network", havingValue = "in-memory")
public class InMemoryDomainNetwork implements DomainNetwork {

    private final Map<String, List<String>> txt = new ConcurrentHashMap<>();
    private final Map<String, List<String>> cname = new ConcurrentHashMap<>();
    private final Map<String, Instant> certificates = new ConcurrentHashMap<>();

    public void setTxt(String name, String... values) {
        txt.put(name, List.of(values));
    }

    public void setCname(String name, String target) {
        if (target == null) {
            cname.remove(name);
        } else {
            cname.put(name, List.of(target));
        }
    }

    public void setCertificate(String hostname, Instant expiry) {
        if (expiry == null) {
            certificates.remove(hostname);
        } else {
            certificates.put(hostname, expiry);
        }
    }

    public void clear() {
        txt.clear();
        cname.clear();
        certificates.clear();
    }

    @Override
    public List<String> txt(String name) {
        return txt.getOrDefault(name, List.of());
    }

    @Override
    public List<String> cname(String name) {
        return cname.getOrDefault(name, List.of());
    }

    @Override
    public Optional<Instant> servedCertificateExpiry(String hostname) {
        return Optional.ofNullable(certificates.get(hostname));
    }
}
