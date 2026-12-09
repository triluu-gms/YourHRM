package vn.yourhrm.saas.internal.application.identity;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.identity.IdentityPolicy;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.IdentityState;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.SecurityEvent;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.identity.IdentityStore;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Security and login activity report (US-SAAS-029, BR-SAAS-085): sign-ins, failures, lockouts, password and MFA
 * changes from Keycloak's events (read live through {@link IdentityProvider#securityEvents}, never copied into
 * {@code saas}), MFA adoption (enrolled vs required among active users) and the admin identity actions of
 * {@code saas.identity_action} (force logouts, MFA resets, policy pushes, login switched / disabled), which are also
 * in Core's audit store through row audit. Exportable as CSV.
 */
@Service
public class SecurityReportService {

    static final int MAX_EVENTS = 5000;
    static final Duration MAX_WINDOW = Duration.ofDays(92);

    public record EventRow(Instant at, String type, UUID userAccountId, String login, String error, String ipAddress) {
    }

    public record ActionRow(Instant at, String action, UUID targetUserAccountId, UUID actorUserAccountId,
            String outcome, String detail) {
    }

    /**
     * @param counts       events per normalised type
     * @param lockedUsers  distinct users locked out in the window
     * @param mfaRequired  active users who must use MFA
     * @param mfaEnrolled  active users with an enrolled OTP
     * @param mfaMissing   active users who must use MFA but have not enrolled yet
     */
    public record Report(Instant from, Instant to, Map<String, Integer> counts, int lockedUsers, int activeUsers,
            int mfaRequired, int mfaEnrolled, int mfaMissing, List<EventRow> events, List<ActionRow> actions) {
    }

    private final IdentityProvider idp;
    private final TenantUserDirectory directory;
    private final IdentityStore store;
    private final IdentitySyncService sync;
    private final BusinessClock clock;
    private final TransactionTemplate tx;

    SecurityReportService(IdentityProvider idp, TenantUserDirectory directory, IdentityStore store,
            IdentitySyncService sync, BusinessClock clock, @Qualifier(SaasDb.TX) PlatformTransactionManager tm) {
        this.idp = idp;
        this.directory = directory;
        this.store = store;
        this.sync = sync;
        this.clock = clock;
        this.tx = new TransactionTemplate(tm);
        this.tx.setReadOnly(true);
    }

    public Report report(Instant from, Instant to) {
        Instant end = to == null ? clock.now() : to;
        Instant start = from == null ? end.minus(Duration.ofDays(30)) : from;
        if (!start.isBefore(end) || Duration.between(start, end).compareTo(MAX_WINDOW) > 0) {
            throw ApiException.unprocessable("invalid-window", "The window must be positive and at most "
                    + MAX_WINDOW.toDays() + " days");
        }
        UUID tenant = TenantContext.current().tenantId();
        List<DirectoryUser> users = directory.withIdentity(tenant);
        Map<UUID, DirectoryUser> byIdentity = new HashMap<>();
        users.forEach(u -> byIdentity.put(u.identityId(), u));

        List<SecurityEvent> raw = IdentityAccessService.call(() -> idp.securityEvents(tenant, start, end, MAX_EVENTS));
        Map<String, Integer> counts = new LinkedHashMap<>();
        Set<UUID> locked = new HashSet<>();
        List<EventRow> events = raw.stream().map(e -> {
            counts.merge(e.type(), 1, Integer::sum);
            if ("LOCKOUT".equals(e.type())) {
                locked.add(e.identityId());
            }
            DirectoryUser u = byIdentity.get(e.identityId());
            return new EventRow(e.at(), e.type(), u == null ? null : u.userAccountId(), u == null ? null : u.login(),
                    e.error(), e.ipAddress());
        }).toList();

        IdentityPolicy policy = sync.policy();
        Set<String> privileged = directory.mfaRequiredRoleCodes(tenant);
        int active = 0;
        int required = 0;
        int enrolled = 0;
        int missing = 0;
        for (DirectoryUser u : users) {
            if (!"ACTIVE".equals(u.status())) {
                continue;
            }
            active++;
            boolean req = IdentitySyncService.mfaRequired(u, policy, privileged);
            Optional<IdentityState> s = IdentityAccessService.call(() -> idp.state(u.identityId()));
            boolean has = s.map(IdentityState::mfaEnrolled).orElse(false);
            required += req ? 1 : 0;
            enrolled += has ? 1 : 0;
            missing += req && !has ? 1 : 0;
        }
        List<ActionRow> actions = tx.execute(st -> store.actions(tenant, start, end, 1000)).stream()
                .map(a -> new ActionRow(a.occurredAt(), a.action(), a.targetUserAccountId(), a.actorUserAccountId(),
                        a.outcome(), a.detail()))
                .toList();
        return new Report(start, end, counts, locked.size(), active, required, enrolled, missing, events, actions);
    }

    /** The report's events and admin actions as CSV (UTF-8, RFC 4180). */
    public String csv(Instant from, Instant to) {
        Report r = report(from, to);
        StringBuilder sb = new StringBuilder("at,source,type,user_account_id,login,detail,ip_address\r\n");
        for (EventRow e : r.events()) {
            row(sb, e.at().toString(), "IDENTITY_PROVIDER", e.type(), str(e.userAccountId()), e.login(), e.error(),
                    e.ipAddress());
        }
        for (ActionRow a : r.actions()) {
            row(sb, a.at().toString(), "ADMIN_ACTION", a.action(), str(a.targetUserAccountId()), null,
                    a.outcome() + " " + a.detail(), null);
        }
        return sb.toString();
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static void row(StringBuilder sb, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            String c = cells[i] == null ? "" : cells[i];
            // neutralise spreadsheet formulas, quote every cell
            if (!c.isEmpty() && "=+-@".indexOf(c.charAt(0)) >= 0) {
                c = "'" + c;
            }
            sb.append('"').append(c.replace("\"", "\"\"")).append('"');
        }
        sb.append("\r\n");
    }
}
