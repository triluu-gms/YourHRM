package vn.yourhrm.saas.internal.infra.integration;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.integration.OutboundUrlPolicy;
import vn.yourhrm.saas.internal.application.integration.WebhookTransport;

/**
 * Outbound HTTP/1.1 POST of the webhooks pinned to the addresses {@link OutboundUrlPolicy#resolveChecked} accepted
 * (D-dev4-08): the name is resolved once, each address checked, and the socket connects to a checked address while
 * TLS still verifies the certificate against the host name (SNI + HTTPS endpoint identification), so a DNS answer
 * that changes between check and connect (rebinding) cannot reach an internal address. Never follows a redirect (a
 * 3xx is just a failed attempt), short connect / read timeouts, and only the status line and at most
 * {@code max-response-bytes} of the answer are read; the body is never stored.
 */
@Component
class HttpWebhookTransport implements WebhookTransport {

    private final OutboundUrlPolicy policy;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final int maxResponseBytes;

    HttpWebhookTransport(OutboundUrlPolicy policy,
            @Value("${yhrm.saas.webhooks.connect-timeout:5s}") Duration connectTimeout,
            @Value("${yhrm.saas.webhooks.timeout:10s}") Duration timeout,
            @Value("${yhrm.saas.webhooks.max-response-bytes:65536}") int maxResponseBytes) {
        this.policy = policy;
        this.connectTimeoutMs = (int) connectTimeout.toMillis();
        this.readTimeoutMs = (int) timeout.toMillis();
        this.maxResponseBytes = maxResponseBytes;
    }

    @Override
    public int post(URI url, Map<String, String> headers, String body) throws Exception {
        List<InetAddress> addresses = policy.resolveChecked(url);
        boolean tls = "https".equalsIgnoreCase(url.getScheme());
        int port = url.getPort() > 0 ? url.getPort() : tls ? 443 : 80;
        IOException last = null;
        for (InetAddress a : addresses) {
            try (Socket socket = open(a, port, url.getHost(), tls)) {
                return exchange(socket, url, port, tls, headers, body);
            } catch (IOException e) {
                last = e;
            }
        }
        throw last != null ? last : new IOException("No address to connect to");
    }

    private Socket open(InetAddress address, int port, String host, boolean tls) throws IOException {
        Socket plain = new Socket();
        plain.connect(new InetSocketAddress(address, port), connectTimeoutMs);
        plain.setSoTimeout(readTimeoutMs);
        if (!tls) {
            return plain;
        }
        try {
            SSLSocket ssl = (SSLSocket) SSLContext.getDefault().getSocketFactory().createSocket(plain, host, port, true);
            SSLParameters p = ssl.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");
            p.setServerNames(List.of(new SNIHostName(host)));
            ssl.setSSLParameters(p);
            ssl.startHandshake();
            return ssl;
        } catch (java.security.NoSuchAlgorithmException e) {
            plain.close();
            throw new IOException(e);
        }
    }

    private int exchange(Socket socket, URI url, int port, boolean tls, Map<String, String> headers, String body)
            throws IOException {
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        String path = (url.getRawPath() == null || url.getRawPath().isEmpty() ? "/" : url.getRawPath())
                + (url.getRawQuery() == null ? "" : "?" + url.getRawQuery());
        boolean defaultPort = port == (tls ? 443 : 80);
        StringBuilder head = new StringBuilder("POST ").append(path).append(" HTTP/1.1\r\n")
                .append("Host: ").append(url.getHost()).append(defaultPort ? "" : ":" + port).append("\r\n")
                .append("Content-Length: ").append(payload.length).append("\r\n")
                .append("Connection: close\r\n");
        headers.forEach((k, v) -> {
            if (k.indexOf('\r') >= 0 || k.indexOf('\n') >= 0 || v.indexOf('\r') >= 0 || v.indexOf('\n') >= 0) {
                throw new IllegalArgumentException("Header with a line break");
            }
            head.append(k).append(": ").append(v).append("\r\n");
        });
        head.append("\r\n");
        OutputStream out = socket.getOutputStream();
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.write(payload);
        out.flush();
        return statusOf(new BufferedInputStream(socket.getInputStream()));
    }

    /** The status code of the status line; reads at most {@code maxResponseBytes}. */
    int statusOf(InputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        int read = 0;
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (++read > Math.min(maxResponseBytes, 8192)) {
                throw new IOException("Status line too long");
            }
            line.append((char) c);
        }
        String s = line.toString().strip();
        String[] parts = s.split(" ", 3);
        if (parts.length < 2 || !parts[0].toUpperCase(Locale.ROOT).startsWith("HTTP/")) {
            throw new IOException("Not an HTTP answer");
        }
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            throw new IOException("Not an HTTP status");
        }
    }
}
