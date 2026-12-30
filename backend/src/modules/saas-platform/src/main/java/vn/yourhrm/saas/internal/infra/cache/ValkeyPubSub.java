package vn.yourhrm.saas.internal.infra.cache;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A minimal Valkey (Redis protocol, RESP2) pub/sub client for cache invalidation: {@code PUBLISH} on a lazily opened
 * connection, and one {@code SUBSCRIBE} connection read by a daemon virtual thread that reconnects with back-off
 * (1 s doubling to 30 s) and calls {@code onSubscribed} after every (re)subscribe. Only the commands needed here
 * ({@code AUTH}, {@code SELECT}, {@code PUBLISH}, {@code SUBSCRIBE}); no TLS (Valkey runs inside the VN cluster,
 * ADR-0017). Messages carry cache keys only.
 */
public final class ValkeyPubSub implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ValkeyPubSub.class);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(30);

    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final int database;
    private final int timeoutMillis;

    private Socket publisher;
    private volatile Socket subscriber;
    private volatile boolean closed;

    public ValkeyPubSub(String host, int port, String username, String password, int database, Duration timeout) {
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.database = database;
        this.timeoutMillis = (int) timeout.toMillis();
    }

    /** {@code redis://[[user]:password@]host[:port][/db]} (also {@code valkey://}). */
    public static ValkeyPubSub fromUri(String uri, Duration timeout) {
        URI u = URI.create(uri);
        if (u.getHost() == null || !List.of("redis", "valkey").contains(u.getScheme())) {
            throw new IllegalArgumentException("Not a redis:// or valkey:// URI: " + u.getScheme() + "://...");
        }
        String user = null;
        String password = null;
        if (u.getRawUserInfo() != null) {
            String info = u.getRawUserInfo();
            int colon = info.indexOf(':');
            user = colon < 0 ? null : decode(info.substring(0, colon));
            password = decode(colon < 0 ? info : info.substring(colon + 1));
            if (user != null && user.isEmpty()) {
                user = null;
            }
        }
        String path = u.getPath() == null ? "" : u.getPath().replace("/", "");
        return new ValkeyPubSub(u.getHost(), u.getPort() < 0 ? 6379 : u.getPort(), user, password,
                path.isEmpty() ? 0 : Integer.parseInt(path), timeout);
    }

    /** Publishes {@code message}; one reconnect on an I/O error. Returns the number of receivers. */
    public synchronized long publish(String channel, String message) {
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                if (publisher == null || publisher.isClosed()) {
                    publisher = connect(false);
                }
                write(publisher.getOutputStream(), "PUBLISH", channel, message);
                Object reply = read(new BufferedInputStream(publisher.getInputStream(), 64));
                return reply instanceof Long n ? n : 0;
            } catch (IOException e) {
                last = e;
                closeQuietly(publisher);
                publisher = null;
            }
        }
        throw new IllegalStateException("Valkey PUBLISH failed: " + last.getMessage(), last);
    }

    /**
     * Runs one command on the publishing connection (e.g. the rate limiter's {@code EVAL}); one reconnect on an I/O
     * error. Returns the decoded reply.
     */
    public synchronized Object command(String... args) {
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                if (publisher == null || publisher.isClosed()) {
                    publisher = connect(false);
                }
                write(publisher.getOutputStream(), args);
                return read(new BufferedInputStream(publisher.getInputStream(), 64));
            } catch (IOException e) {
                last = e;
                closeQuietly(publisher);
                publisher = null;
            }
        }
        throw new IllegalStateException("Valkey " + args[0] + " failed: " + last.getMessage(), last);
    }

    /**
     * Subscribes to {@code channel} on a background thread; {@code onMessage} gets each message's payload,
     * {@code onSubscribed} runs after every successful (re)subscribe.
     */
    public void subscribe(String channel, Consumer<String> onMessage, Runnable onSubscribed) {
        Thread.ofVirtual().name("valkey-sub-" + channel).start(() -> listen(channel, onMessage, onSubscribed));
    }

    private void listen(String channel, Consumer<String> onMessage, Runnable onSubscribed) {
        Duration backoff = Duration.ofSeconds(1);
        while (!closed) {
            try (Socket s = connect(true)) {
                subscriber = s;
                write(s.getOutputStream(), "SUBSCRIBE", channel);
                InputStream in = new BufferedInputStream(s.getInputStream());
                while (!closed) {
                    Object reply = read(in);
                    if (!(reply instanceof List<?> parts) || parts.size() < 3) {
                        continue;
                    }
                    String type = String.valueOf(parts.get(0));
                    if ("subscribe".equals(type)) {
                        backoff = Duration.ofSeconds(1);
                        safely(onSubscribed);
                    } else if ("message".equals(type)) {
                        String payload = String.valueOf(parts.get(2));
                        safely(() -> onMessage.accept(payload));
                    }
                }
            } catch (IOException | RuntimeException e) {
                if (closed) {
                    return;
                }
                log.warn("Valkey subscription to {} lost ({}); reconnecting in {} s", channel, e.toString(),
                        backoff.toSeconds());
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
                backoff = backoff.multipliedBy(2).compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : backoff.multipliedBy(2);
            }
        }
    }

    private Socket connect(boolean subscriber) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), timeoutMillis);
        // the subscriber blocks until a message arrives; only the publisher has a read timeout
        s.setSoTimeout(subscriber ? 0 : timeoutMillis);
        s.setKeepAlive(true);
        InputStream in = new BufferedInputStream(s.getInputStream(), 64);
        if (password != null) {
            if (username != null) {
                write(s.getOutputStream(), "AUTH", username, password);
            } else {
                write(s.getOutputStream(), "AUTH", password);
            }
            read(in);
        }
        if (database != 0) {
            write(s.getOutputStream(), "SELECT", Integer.toString(database));
            read(in);
        }
        return s;
    }

    // ---------------------------------------------------------------- RESP2

    static void write(OutputStream out, String... args) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes(("*" + args.length + "\r\n").getBytes(StandardCharsets.US_ASCII));
        for (String a : args) {
            byte[] bytes = a.getBytes(StandardCharsets.UTF_8);
            b.writeBytes(("$" + bytes.length + "\r\n").getBytes(StandardCharsets.US_ASCII));
            b.writeBytes(bytes);
            b.writeBytes("\r\n".getBytes(StandardCharsets.US_ASCII));
        }
        out.write(b.toByteArray());
        out.flush();
    }

    /** One reply: String (simple / bulk), Long, List or null; an error reply throws. */
    static Object read(InputStream in) throws IOException {
        int type = in.read();
        if (type < 0) {
            throw new IOException("connection closed");
        }
        String line = line(in);
        return switch (type) {
            case '+' -> line;
            case '-' -> throw new IOException("Valkey error: " + line);
            case ':' -> Long.parseLong(line);
            case '$' -> {
                int len = Integer.parseInt(line);
                if (len < 0) {
                    yield null;
                }
                byte[] data = in.readNBytes(len);
                if (data.length < len) {
                    throw new IOException("connection closed");
                }
                line(in);
                yield new String(data, StandardCharsets.UTF_8);
            }
            case '*' -> {
                int n = Integer.parseInt(line);
                if (n < 0) {
                    yield null;
                }
                List<Object> items = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    items.add(read(in));
                }
                yield items;
            }
            default -> throw new IOException("Unexpected RESP type " + (char) type);
        };
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\r') {
                if (in.read() != '\n') {
                    throw new IOException("malformed RESP line");
                }
                return b.toString(StandardCharsets.UTF_8);
            }
            b.write(c);
        }
        throw new IOException("connection closed");
    }

    private static void safely(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            log.warn("Cache invalidation handler failed: {}", e.toString());
        }
    }

    private static String decode(String s) {
        return URLDecoder.decode(s, StandardCharsets.UTF_8);
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // closing anyway
            }
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        closeQuietly(publisher);
        closeQuietly(subscriber);
    }
}
