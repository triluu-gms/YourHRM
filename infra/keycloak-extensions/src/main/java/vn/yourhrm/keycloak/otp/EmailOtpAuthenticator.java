package vn.yourhrm.keycloak.otp;

import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.jboss.logging.Logger;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.Authenticator;
import org.keycloak.email.EmailException;
import org.keycloak.email.EmailTemplateProvider;
import org.keycloak.events.Errors;
import org.keycloak.models.AuthenticatorConfigModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.sessions.AuthenticationSessionModel;

/**
 * E-mail one-time code (ADR-0005 / R2-04: "MFA by TOTP or e-mail OTP"; US-SAAS-027: the former employee's only
 * factor). Sends a numeric code to the user's e-mail and checks it on the same authentication session:
 * <ul>
 * <li>the code is never stored in clear: the session note holds a salted SHA-256, its expiry and the attempt count;</li>
 * <li>{@code maxAttempts} wrong codes fail the step (brute-force protection also counts it);</li>
 * <li>"send a new code" is refused before {@code resendSeconds}.</li>
 * </ul>
 * Used as an ALTERNATIVE next to TOTP for the second factor (step-up to ACR level 2, MFA by role) and as the REQUIRED
 * factor of the former-employee branch ({@code yhrm_login_mode=EMAIL_OTP}, set by the SaaS identity sync).
 */
public class EmailOtpAuthenticator implements Authenticator {

    private static final Logger LOG = Logger.getLogger(EmailOtpAuthenticator.class);

    static final String NOTE_HASH = "yhrm.otp.hash";
    static final String NOTE_SALT = "yhrm.otp.salt";
    static final String NOTE_EXPIRES = "yhrm.otp.expires";
    static final String NOTE_SENT = "yhrm.otp.sent";
    static final String NOTE_ATTEMPTS = "yhrm.otp.attempts";
    static final String FORM = "yhrm-email-otp.ftl";

    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        UserModel user = context.getUser();
        if (user == null || user.getEmail() == null || user.getEmail().isBlank()) {
            // no address to send to: this factor cannot be used (another alternative, or the flow fails)
            context.attempted();
            return;
        }
        if (!send(context, false)) {
            return;
        }
        context.challenge(form(context, null, null));
    }

    @Override
    public void action(AuthenticationFlowContext context) {
        MultivaluedMap<String, String> form = context.getHttpRequest().getDecodedFormParameters();
        if (form.containsKey("resend")) {
            if (send(context, true)) {
                context.challenge(form(context, null, "yhrmOtpResent"));
            }
            return;
        }
        AuthenticationSessionModel auth = context.getAuthenticationSession();
        Settings s = Settings.of(context.getAuthenticatorConfig());
        String hash = auth.getAuthNote(NOTE_HASH);
        long expires = parse(auth.getAuthNote(NOTE_EXPIRES));
        int attempts = (int) parse(auth.getAuthNote(NOTE_ATTEMPTS));
        if (hash == null) {
            context.challenge(form(context, "yhrmOtpExpired", null));
            return;
        }
        if (System.currentTimeMillis() > expires) {
            clear(auth);
            context.getEvent().error(Errors.EXPIRED_CODE);
            context.failureChallenge(AuthenticationFlowError.EXPIRED_CODE, form(context, "yhrmOtpExpired", null));
            return;
        }
        String code = form.getFirst("code") == null ? "" : form.getFirst("code").trim();
        if (!MessageDigest.isEqual(hash.getBytes(StandardCharsets.US_ASCII),
                sha256(auth.getAuthNote(NOTE_SALT), code).getBytes(StandardCharsets.US_ASCII))) {
            attempts++;
            auth.setAuthNote(NOTE_ATTEMPTS, Integer.toString(attempts));
            context.getEvent().user(context.getUser()).error(Errors.INVALID_USER_CREDENTIALS);
            if (attempts >= s.maxAttempts) {
                clear(auth);
                context.failureChallenge(AuthenticationFlowError.INVALID_CREDENTIALS,
                        form(context, "yhrmOtpLocked", null));
            } else {
                context.failureChallenge(AuthenticationFlowError.INVALID_CREDENTIALS,
                        form(context, "yhrmOtpInvalid", null));
            }
            return;
        }
        clear(auth);
        context.success();
    }

    /** Generates, stores (hashed) and e-mails a new code. False when it was not sent (a challenge is already set). */
    private boolean send(AuthenticationFlowContext context, boolean resend) {
        AuthenticationSessionModel auth = context.getAuthenticationSession();
        Settings s = Settings.of(context.getAuthenticatorConfig());
        long now = System.currentTimeMillis();
        long sent = parse(auth.getAuthNote(NOTE_SENT));
        if (resend && now - sent < s.resendSeconds * 1000L) {
            context.challenge(form(context, "yhrmOtpResendTooSoon", null));
            return false;
        }
        if (!resend && auth.getAuthNote(NOTE_HASH) != null && now < parse(auth.getAuthNote(NOTE_EXPIRES))) {
            return true;    // the page was reloaded: keep the code already sent
        }
        String code = code(s.length);
        String salt = HexFormat.of().formatHex(RANDOM.generateSeed(16));
        auth.setAuthNote(NOTE_SALT, salt);
        auth.setAuthNote(NOTE_HASH, sha256(salt, code));
        auth.setAuthNote(NOTE_EXPIRES, Long.toString(now + s.ttlSeconds * 1000L));
        auth.setAuthNote(NOTE_SENT, Long.toString(now));
        auth.setAuthNote(NOTE_ATTEMPTS, "0");
        KeycloakSession session = context.getSession();
        RealmModel realm = context.getRealm();
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("code", code);
        attributes.put("ttlMinutes", Math.max(1, s.ttlSeconds / 60));
        try {
            session.getProvider(EmailTemplateProvider.class).setRealm(realm).setUser(context.getUser())
                    .setAuthenticationSession(auth)
                    .send("yhrmOtpSubject", List.of(realm.getDisplayName() == null ? realm.getName()
                            : realm.getDisplayName()), "yhrm-email-otp.ftl", attributes);
            context.getEvent().detail("yhrm_otp", resend ? "resent" : "sent");
            return true;
        } catch (EmailException e) {
            LOG.warnf("E-mail OTP could not be sent for user %s: %s", context.getUser().getId(), e.getMessage());
            clear(auth);
            context.failureChallenge(AuthenticationFlowError.INTERNAL_ERROR, form(context, "yhrmOtpSendFailed", null));
            return false;
        }
    }

    private static Response form(AuthenticationFlowContext context, String error, String info) {
        var f = context.form().setAttribute("email", mask(context.getUser().getEmail()));
        if (error != null) {
            f.setError(error);
        }
        if (info != null) {
            f.setInfo(info);
        }
        return f.createForm(FORM);
    }

    /** a****@example.com: enough to recognise the mailbox, not enough to learn it. */
    static String mask(String email) {
        if (email == null) {
            return "";
        }
        int at = email.indexOf('@');
        return at <= 1 ? "***" + email.substring(Math.max(at, 0)) : email.charAt(0) + "****" + email.substring(at);
    }

    static String code(int length) {
        StringBuilder b = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            b.append(RANDOM.nextInt(10));
        }
        return b.toString();
    }

    static String sha256(String salt, String code) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(d.digest((salt + ":" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void clear(AuthenticationSessionModel auth) {
        for (String n : List.of(NOTE_HASH, NOTE_SALT, NOTE_EXPIRES, NOTE_ATTEMPTS)) {
            auth.removeAuthNote(n);
        }
    }

    private static long parse(String v) {
        try {
            return v == null ? 0L : Long.parseLong(v);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    @Override
    public boolean requiresUser() {
        return true;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return user.getEmail() != null && !user.getEmail().isBlank();
    }

    @Override
    public void setRequiredActions(KeycloakSession session, RealmModel realm, UserModel user) {
        // nothing to enrol: the e-mail address is the factor
    }

    @Override
    public void close() {
    }

    /** Authenticator config (Admin console → flow → step settings); defaults when not configured. */
    record Settings(int length, int ttlSeconds, int maxAttempts, int resendSeconds) {

        static Settings of(AuthenticatorConfigModel config) {
            Map<String, String> c = config == null || config.getConfig() == null ? Map.of() : config.getConfig();
            return new Settings(num(c, EmailOtpAuthenticatorFactory.LENGTH, 6),
                    num(c, EmailOtpAuthenticatorFactory.TTL, 300), num(c, EmailOtpAuthenticatorFactory.ATTEMPTS, 5),
                    num(c, EmailOtpAuthenticatorFactory.RESEND, 60));
        }

        private static int num(Map<String, String> c, String key, int fallback) {
            try {
                return c.containsKey(key) ? Integer.parseInt(c.get(key).trim()) : fallback;
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
    }
}
