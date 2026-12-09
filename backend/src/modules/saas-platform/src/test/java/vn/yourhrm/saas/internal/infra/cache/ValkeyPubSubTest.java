package vn.yourhrm.saas.internal.infra.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** The RESP client against a fake Valkey: AUTH + PUBLISH, SUBSCRIBE with messages and the on-subscribe callback. */
class ValkeyPubSubTest {

    @Test
    void publishesAndReceives() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            BlockingQueue<List<?>> commands = new ArrayBlockingQueue<>(10);
            Thread.ofVirtual().start(() -> {
                try {
                    for (int c = 0; c < 2; c++) {
                        Socket s = server.accept();
                        Thread.ofVirtual().start(() -> serve(s, commands));
                    }
                } catch (Exception ignored) {
                    // closed
                }
            });
            ValkeyPubSub client = ValkeyPubSub.fromUri("redis://:secret@localhost:" + server.getLocalPort(),
                    Duration.ofSeconds(2));
            BlockingQueue<String> received = new ArrayBlockingQueue<>(10);
            CountDownLatch subscribed = new CountDownLatch(1);
            client.subscribe("ch", received::add, subscribed::countDown);
            assertThat(subscribed.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(received.poll(5, TimeUnit.SECONDS)).isEqualTo("hello from server");

            assertThat(client.publish("ch", "LEGAL_PACKS")).isEqualTo(1);
            List<List<?>> seen = new java.util.ArrayList<>();
            commands.drainTo(seen);
            assertThat(seen).contains(List.of("AUTH", "secret"), List.of("SUBSCRIBE", "ch"),
                    List.of("PUBLISH", "ch", "LEGAL_PACKS"));
            client.close();
        }
    }

    private static void serve(Socket s, BlockingQueue<List<?>> commands) {
        try (s) {
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            while (true) {
                List<?> cmd = (List<?>) ValkeyPubSub.read(in);
                commands.add(cmd);
                switch (String.valueOf(cmd.get(0))) {
                    case "AUTH" -> out.write("+OK\r\n".getBytes(StandardCharsets.US_ASCII));
                    case "PUBLISH" -> out.write(":1\r\n".getBytes(StandardCharsets.US_ASCII));
                    case "SUBSCRIBE" -> {
                        out.write("*3\r\n$9\r\nsubscribe\r\n$2\r\nch\r\n:1\r\n".getBytes(StandardCharsets.US_ASCII));
                        out.write("*3\r\n$7\r\nmessage\r\n$2\r\nch\r\n$17\r\nhello from server\r\n"
                                .getBytes(StandardCharsets.US_ASCII));
                    }
                    default -> out.write("-ERR unknown\r\n".getBytes(StandardCharsets.US_ASCII));
                }
                out.flush();
            }
        } catch (Exception ignored) {
            // client went away
        }
    }
}
