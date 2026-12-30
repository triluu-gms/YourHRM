package vn.yourhrm.saas.internal.infra.whitelabel;

import java.net.InetSocketAddress;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.DirContext;
import javax.naming.directory.InitialDirContext;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.whitelabel.DomainNetwork;

/**
 * Public DNS through the JDK's JNDI DNS provider (the resolvers of the host) and the served certificate through a TLS
 * handshake with SNI and host-name verification against the JDK trust store. Short timeouts: a check never holds a
 * request or the nightly job for long.
 */
@Component
@ConditionalOnProperty(name = "yhrm.saas.white-label.network", havingValue = "live", matchIfMissing = true)
class LiveDomainNetwork implements DomainNetwork {

    private static final Logger log = LoggerFactory.getLogger(LiveDomainNetwork.class);
    private static final int TIMEOUT_MS = 5_000;

    @Override
    public List<String> txt(String name) {
        List<String> out = new ArrayList<>();
        for (String v : records(name, "TXT")) {
            // "v=spf1 " "include:..." -> joined; quotes removed
            out.add(v.replaceAll("\"\\s*\"", "").replace("\"", ""));
        }
        return out;
    }

    @Override
    public List<String> cname(String name) {
        return records(name, "CNAME").stream().map(LiveDomainNetwork::normalise).toList();
    }

    @Override
    public Optional<Instant> servedCertificateExpiry(String hostname) {
        try {
            SSLContext ctx = SSLContext.getDefault();
            try (SSLSocket socket = (SSLSocket) ctx.getSocketFactory().createSocket()) {
                socket.connect(new InetSocketAddress(hostname, 443), TIMEOUT_MS);
                socket.setSoTimeout(TIMEOUT_MS);
                SSLParameters p = socket.getSSLParameters();
                p.setServerNames(List.of(new SNIHostName(hostname)));
                p.setEndpointIdentificationAlgorithm("HTTPS");
                socket.setSSLParameters(p);
                socket.startHandshake();
                X509Certificate leaf = (X509Certificate) socket.getSession().getPeerCertificates()[0];
                return Optional.of(leaf.getNotAfter().toInstant());
            }
        } catch (Exception e) {
            log.debug("No valid certificate served for {}: {}", hostname, e.toString());
            return Optional.empty();
        }
    }

    private static List<String> records(String name, String type) {
        Hashtable<String, String> env = new Hashtable<>();
        env.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
        env.put("com.sun.jndi.dns.timeout.initial", "2000");
        env.put("com.sun.jndi.dns.timeout.retries", "2");
        List<String> out = new ArrayList<>();
        DirContext ctx = null;
        try {
            ctx = new InitialDirContext(env);
            Attributes attrs = ctx.getAttributes("dns:/" + name, new String[] {type});
            Attribute a = attrs.get(type);
            if (a != null) {
                NamingEnumeration<?> e = a.getAll();
                while (e.hasMore()) {
                    out.add(String.valueOf(e.next()));
                }
            }
        } catch (NamingException e) {
            log.debug("DNS {} {} not resolved: {}", type, name, e.toString());
        } finally {
            if (ctx != null) {
                try {
                    ctx.close();
                } catch (NamingException ignored) {
                    // nothing to release
                }
            }
        }
        return out;
    }

    static String normalise(String host) {
        String h = host.strip().toLowerCase(Locale.ROOT);
        return h.endsWith(".") ? h.substring(0, h.length() - 1) : h;
    }
}
