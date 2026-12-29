package vn.yourhrm.recruitment.internal.hire;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.common.crypto.DataKeys;
import vn.yourhrm.shared.common.crypto.DataKeys.DataKey;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The HMAC keys of the candidate portal (D-rec-dev4-02, ADR-0026; {@code rec.portal_signing_key}). There is no
 * signing key in configuration any more: each tenant's key is a data key of the SaaS key service ({@link DataKeys},
 * OpenBao transit in real environments, {@code DevKeys} in the dev profile, {@code TestDataKeys} in tests), stored
 * only in its form wrapped by the tenant KEK, unwrapped in memory when used. Without a key service the portal fails
 * closed (503 {@code keyring-unavailable}).
 *
 * <p>Versions and rotation:
 * <ul>
 *   <li>every token carries the version of the key that signed it;</li>
 *   <li>one ACTIVE version per tenant signs; it is created on first use and rotated automatically when it is older than
 *       {@code yhrm.recruitment.portal.key-max-age} (default 90 days) the next time a link is issued;</li>
 *   <li>{@link #rotate} (HR / security, {@code POST /api/v1/recruitment/portal-keys/rotate}) retires the ACTIVE version;
 *       the retired version still verifies during {@code yhrm.recruitment.portal.key-grace} (default 7 days = the link
 *       validity), the version before it no longer does; an emergency rotation ({@code COMPROMISED}) ends the grace at
 *       once, so every link and session signed before it is refused.</li>
 * </ul>
 * Unwrapped keys are cached per (tenant, version) since a version's key never changes; statuses and grace ends are
 * read from the database at every verification, so a rotation on another instance applies at once.
 */
@Component
public class PortalSigningKeys {

    /** Rotation reasons ({@code rec.portal_signing_key.rotation_reason}). */
    public static final String SCHEDULED = "SCHEDULED";
    public static final String MANUAL = "MANUAL";
    public static final String COMPROMISED = "COMPROMISED";

    /** A usable key: {@code verifyUntil} is null for the ACTIVE version. Never logged. */
    public record SigningKey(int version, byte[] key, Instant verifyUntil) {
    }

    /** What a key version looks like to HR (no key material). */
    public record KeyStatus(int version, String status, Instant activatedAt, Instant retiredAt, Instant verifyUntil,
            String rotationReason) {
    }

    /** The result of a rotation. */
    public record Rotation(int activeVersion, Integer previousVersion, Instant previousVerifyUntil, String reason) {
    }

    private record Meta(UUID id, int version, byte[] wrapped, int wrapVersion, String status, Instant activatedAt,
            Instant verifyUntil) {
    }

    private final RecDb db;
    private final ObjectProvider<DataKeys> dataKeys;
    private final BusinessClock clock;
    private final TransactionTemplate readTx;
    private final Duration grace;
    private final Duration maxAge;
    private final Map<String, byte[]> plaintext = new ConcurrentHashMap<>();

    public PortalSigningKeys(RecDb db, ObjectProvider<DataKeys> dataKeys, BusinessClock clock,
            @Qualifier(RecDb.TX) PlatformTransactionManager recTm,
            @Value("${yhrm.recruitment.portal.key-grace:P7D}") Duration grace,
            @Value("${yhrm.recruitment.portal.key-max-age:P90D}") Duration maxAge) {
        this.db = db;
        this.dataKeys = dataKeys;
        this.clock = clock;
        this.readTx = new TransactionTemplate(recTm);
        this.readTx.setReadOnly(true);
        this.grace = grace;
        this.maxAge = maxAge;
    }

    /**
     * The key that signs new links of the tenant: created on first use, rotated ({@value #SCHEDULED}) when older than
     * the maximum age. Inside the tenant's Recruitment (read-write) transaction.
     */
    SigningKey signingKeyForIssue(UUID tenantId) {
        lock(tenantId);
        Optional<Meta> active = active(tenantId);
        if (active.isEmpty()) {
            return unwrapped(tenantId, create(tenantId, 1, null));
        }
        if (!clock.now().isBefore(active.get().activatedAt().plus(maxAge))) {
            rotateLocked(tenantId, SCHEDULED, false);
            return unwrapped(tenantId, active(tenantId).orElseThrow());
        }
        return unwrapped(tenantId, active.get());
    }

    /** The ACTIVE key (signs the sessions of a verified call); inside the tenant's Recruitment transaction. */
    SigningKey currentKey(UUID tenantId) {
        return active(tenantId).map(m -> unwrapped(tenantId, m))
                .orElseThrow(() -> new IllegalStateException("No active portal signing key"));
    }

    /**
     * The key of {@code version} if it still verifies: the ACTIVE version, or the version retired last while its grace
     * lasts. Joins the caller's Recruitment transaction, or reads in its own one bound to {@code tenantId} (the portal
     * checks a token before it binds the tenant).
     */
    Optional<SigningKey> verifyingKey(UUID tenantId, int version) {
        Optional<TenantContext> bound = TenantContext.optional();
        if (bound.isPresent() && !bound.get().tenantId().equals(tenantId)) {
            return Optional.empty();
        }
        try {
            if (bound.isPresent()) {
                return readTx.execute(s -> verifying(tenantId, version));
            }
            TenantContext ctx = new TenantContext(tenantId, null, "candidate-portal", UUID.randomUUID().toString(),
                    "vi");
            return TenantContext.callWith(ctx, () -> readTx.execute(s -> verifying(tenantId, version)));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Retires the ACTIVE version and activates a new one. {@value #COMPROMISED} ends the grace of every retired version
     * at once (every link and session signed before is refused); otherwise the retired version verifies for the grace
     * period. Inside the tenant's Recruitment transaction; the caller audits.
     */
    Rotation rotate(UUID tenantId, String reason) {
        lock(tenantId);
        return rotateLocked(tenantId, reason, COMPROMISED.equals(reason));
    }

    /** Every version of the tenant, newest first (no key material). */
    List<KeyStatus> statuses(UUID tenantId) {
        return db.jdbc().sql("""
                        select key_version, status, activated_at, retired_at, verify_until, rotation_reason
                          from rec.portal_signing_key where tenant_id = :t order by key_version desc""")
                .param("t", tenantId)
                .query((rs, n) -> new KeyStatus(rs.getInt(1), rs.getString(2), instant(rs.getTimestamp(3)),
                        instant(rs.getTimestamp(4)), instant(rs.getTimestamp(5)), rs.getString(6)))
                .list();
    }

    // ------------------------------------------------------------------------------------------------ internals

    private Optional<SigningKey> verifying(UUID tenantId, int version) {
        List<Meta> usable = db.jdbc().sql(META_SQL + """
                         where tenant_id = :t and (status = 'ACTIVE' or status = 'RETIRED')
                         order by key_version desc limit 2""")
                .param("t", tenantId).query(PortalSigningKeys::meta).list();
        Instant now = clock.now();
        for (Meta m : usable) {
            if (m.version() != version) {
                continue;
            }
            if ("ACTIVE".equals(m.status()) || (m.verifyUntil() != null && now.isBefore(m.verifyUntil()))) {
                return Optional.of(unwrapped(tenantId, m));
            }
        }
        return Optional.empty();
    }

    private Rotation rotateLocked(UUID tenantId, String reason, boolean endGrace) {
        Optional<Meta> active = active(tenantId);
        Instant now = clock.now();
        Instant verifyUntil = endGrace ? now : now.plus(grace);
        if (endGrace) {
            db.jdbc().sql("""
                            update rec.portal_signing_key set verify_until = :now, updated_by = :u
                             where tenant_id = :t and status = 'RETIRED' and verify_until > :now""")
                    .param("now", Timestamp.from(now)).param("u", user()).param("t", tenantId).update();
        }
        active.ifPresent(a -> db.jdbc().sql("""
                        update rec.portal_signing_key
                           set status = 'RETIRED', retired_at = :now, verify_until = :vu, rotation_reason = :r,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("now", Timestamp.from(now)).param("vu", Timestamp.from(verifyUntil)).param("r", reason)
                .param("u", user()).param("t", tenantId).param("id", a.id()).update());
        int next = db.jdbc().sql("select coalesce(max(key_version), 0) + 1 from rec.portal_signing_key where tenant_id = :t")
                .param("t", tenantId).query(Integer.class).single();
        create(tenantId, next, reason);
        return new Rotation(next, active.map(Meta::version).orElse(null), active.isPresent() ? verifyUntil : null,
                reason);
    }

    private Meta create(UUID tenantId, int version, String reason) {
        DataKey key = keys().generate(tenantId);
        try {
            db.jdbc().sql("""
                            insert into rec.portal_signing_key (tenant_id, key_version, wrapped_key, wrap_key_version,
                                   status, activated_at, created_by, updated_by)
                            values (:t, :v, :w, :wv, 'ACTIVE', :now, :u, :u)""")
                    .param("t", tenantId).param("v", version).param("w", key.wrapped())
                    .param("wv", key.keyVersion()).param("now", Timestamp.from(clock.now())).param("u", user())
                    .update();
            plaintext.put(tenantId + "/" + version, key.plaintext().clone());
        } finally {
            java.util.Arrays.fill(key.plaintext(), (byte) 0);
        }
        return active(tenantId).orElseThrow();
    }

    private Optional<Meta> active(UUID tenantId) {
        return db.jdbc().sql(META_SQL + " where tenant_id = :t and status = 'ACTIVE'")
                .param("t", tenantId).query(PortalSigningKeys::meta).optional();
    }

    private SigningKey unwrapped(UUID tenantId, Meta m) {
        byte[] key = plaintext.computeIfAbsent(tenantId + "/" + m.version(),
                k -> keys().unwrap(tenantId, m.wrapped(), m.wrapVersion()));
        return new SigningKey(m.version(), key, "ACTIVE".equals(m.status()) ? null : m.verifyUntil());
    }

    /** Serialises key creation / rotation of a tenant (first use from two requests at once). */
    private void lock(UUID tenantId) {
        db.jdbc().sql("select pg_advisory_xact_lock(hashtextextended('rec.portal_signing_key:' || :t, 0))")
                .param("t", tenantId.toString()).query().singleRow();
    }

    private DataKeys keys() {
        DataKeys k = dataKeys.getIfAvailable();
        if (k == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "keyring-unavailable",
                    "The key service is not available; the candidate portal is closed");
        }
        return k;
    }

    private static UUID user() {
        return TenantContext.optional().map(TenantContext::userAccountId).orElse(null);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static final String META_SQL = """
            select id, key_version, wrapped_key, wrap_key_version, status, activated_at, verify_until
              from rec.portal_signing_key
            """;

    private static Meta meta(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Meta(rs.getObject(1, UUID.class), rs.getInt(2), rs.getBytes(3), rs.getInt(4), rs.getString(5),
                rs.getTimestamp(6).toInstant(), instant(rs.getTimestamp(7)));
    }
}
