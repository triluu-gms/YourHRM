package vn.yourhrm.saas.internal.application.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Seals the platform audit chain (US-SAAS-020, same mechanics as Core's tenant chain, ADR-0027): runs
 * {@code saas.seal_platform_audit} on a connection of the role {@code yhrm_audit_sealer}, the only role that may
 * write the seal columns and the chain head. {@link PlatformAuditSealerScheduling} runs it when a sealer connection
 * is configured.
 */
@Component
public class PlatformAuditSealer {

    private static final Logger log = LoggerFactory.getLogger(PlatformAuditSealer.class);

    /** Seals the pending events (older than 2 s, in id order); returns the number sealed. */
    public int sealPending(JdbcTemplate sealer) {
        try {
            Integer n = sealer.queryForObject("select saas.seal_platform_audit()", Integer.class);
            return n == null ? 0 : n;
        } catch (RuntimeException ex) {
            log.error("Sealing the platform audit chain failed; retried on the next run", ex);
            return 0;
        }
    }
}
