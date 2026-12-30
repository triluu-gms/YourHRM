package vn.yourhrm.recruitment.internal.opening;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * NFR-REC-003 bot protection of the apply form: a CAPTCHA token ({@link CaptchaVerifier} port; adapter {@code none} by
 * default, {@code stub} in dev/test only), a sliding-window rate
 * limit per client and opening, and the CV file check (at most 10 MB; PDF, DOC, DOCX, JPG or PNG recognised by their
 * magic bytes, not by the name). Virus scanning is done by Core's document service when the file is stored.
 */
@Component
class ApplyGuard {

    static final long MAX_CV_BYTES = 10L * 1024 * 1024;
    static final Set<String> MEDIA = Set.of("application/pdf", "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "image/jpeg", "image/png");

    /** Port to the CAPTCHA provider (reCAPTCHA / hCaptcha / Turnstile: open). */
    interface CaptchaVerifier {
        boolean verify(String token, String clientIp);
    }

    /**
     * Default adapter (REC-P2C-03) while no provider is chosen: no token is asked for; the apply form relies on the
     * rate limit, the CV check and Core's virus scan.
     */
    @Component
    @ConditionalOnProperty(name = "yhrm.recruitment.captcha.adapter", havingValue = "none", matchIfMissing = true)
    static class NoCaptchaVerifier implements CaptchaVerifier {
        @Override
        public boolean verify(String token, String clientIp) {
            return true;
        }
    }

    /**
     * Dev / test adapter: any non-blank token but "fail" passes. No external call. It accepts every real token, so a
     * production profile refuses to start with it (REC-P2C-03).
     */
    @Component
    @ConditionalOnProperty(name = "yhrm.recruitment.captcha.adapter", havingValue = "stub")
    static class StubCaptchaVerifier implements CaptchaVerifier {

        private static final Set<String> PRODUCTION = Set.of("prod", "production");

        StubCaptchaVerifier(Environment env) {
            boolean production = Arrays.stream(env.getActiveProfiles())
                    .anyMatch(p -> PRODUCTION.contains(p.toLowerCase(Locale.ROOT)));
            if (production) {
                throw new IllegalStateException("The stub CAPTCHA verifier accepts any token and must not run under"
                        + " a production profile (REC-P2C-03): set yhrm.recruitment.captcha.adapter=none or a real"
                        + " provider");
            }
        }

        @Override
        public boolean verify(String token, String clientIp) {
            return token != null && !token.isBlank() && !"fail".equals(token);
        }
    }

    private final CaptchaVerifier captcha;
    private final int limit;
    private final Duration window;
    private final Map<String, Deque<Instant>> hits = new ConcurrentHashMap<>();

    ApplyGuard(CaptchaVerifier captcha,
            @Value("${yhrm.recruitment.career-site.apply-limit:5}") int limit,
            @Value("${yhrm.recruitment.career-site.apply-window:PT10M}") Duration window) {
        this.captcha = captcha;
        this.limit = limit;
        this.window = window;
    }

    void captcha(String token, String clientIp) {
        if (!captcha.verify(token, clientIp)) {
            throw ApiException.unprocessable("captcha-failed", "The CAPTCHA check failed");
        }
    }

    /** Counts one attempt of {@code key} (tenant, client, opening); 429-like conflict past the limit. */
    void rateLimit(String key) {
        Instant now = Instant.now();
        Deque<Instant> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst().isBefore(now.minus(window))) {
                q.pollFirst();
            }
            if (q.size() >= limit) {
                throw new ApiException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "rate-limited",
                        "Too many applications from this client; try again later");
            }
            q.addLast(now);
        }
        if (hits.size() > 50_000) {
            hits.entrySet().removeIf(e -> e.getValue().isEmpty());
        }
    }

    /** The media type the content really is, or 422. */
    static String cvMediaType(byte[] content) {
        if (content == null || content.length == 0) {
            throw ApiException.unprocessable("cv-required", "A CV file is required");
        }
        if (content.length > MAX_CV_BYTES) {
            throw ApiException.unprocessable("cv-too-large", "The CV file is larger than 10 MB");
        }
        String type = sniff(content);
        if (type == null) {
            throw ApiException.unprocessable("cv-type-not-allowed", "The CV must be a PDF, DOC, DOCX, JPG or PNG file");
        }
        return type;
    }

    static String sniff(byte[] b) {
        if (starts(b, 0x25, 0x50, 0x44, 0x46)) {
            return "application/pdf";
        }
        if (starts(b, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) {
            return "application/msword";
        }
        if (starts(b, 0x50, 0x4B, 0x03, 0x04) && contains(b, "word/")) {
            return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        }
        if (starts(b, 0xFF, 0xD8, 0xFF)) {
            return "image/jpeg";
        }
        if (starts(b, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return "image/png";
        }
        return null;
    }

    private static boolean starts(byte[] b, int... magic) {
        if (b.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if ((b[i] & 0xFF) != magic[i]) {
                return false;
            }
        }
        return true;
    }

    /** A DOCX is a zip whose entry names include "word/" (local file headers carry names in plain). */
    private static boolean contains(byte[] b, String ascii) {
        byte[] n = ascii.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i <= b.length - n.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (b[i + j] != n[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
