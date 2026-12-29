package vn.yourhrm.saas.internal.application.whitelabel;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.whitelabel.DomainChecks.HostResult;
import vn.yourhrm.saas.internal.application.whitelabel.DomainChecks.HostState;
import vn.yourhrm.saas.internal.application.whitelabel.DomainChecks.SenderResult;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelPlatformStore;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelPlatformStore.TenantHost;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelPlatformStore.TenantSender;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelStore.CustomDomain;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelStore.SenderDomain;

/**
 * Re-checks every tenant's sender domain and custom host name (BR-SAAS-029/030), nightly and on an operator's demand,
 * on the platform pool (caller binds {@code PlatformContext}). A domain that loses a DNS record falls back (sender →
 * FAILED, platform From; host → FAILED, the edge stops renewing), a certificate is tracked to ISSUED / EXPIRING, and
 * every change of status is a platform audit event ({@code CUSTOM_DOMAIN_STATUS} / {@code SENDER_DOMAIN_STATUS}).
 */
@Service
public class DomainRecheckService {

    private static final Logger log = LoggerFactory.getLogger(DomainRecheckService.class);

    /** One domain whose status changed. */
    public record Change(UUID tenantId, String kind, String name, String from, String to) {
    }

    public record Report(int senderDomains, int customDomains, List<Change> changes) {
    }

    /** Ops overview row. */
    public record DomainRow(UUID tenantId, String kind, String name, String status, String certStatus,
            Instant certExpiresAt, Instant lastCheckedAt, String lastError) {
    }

    private final WhiteLabelPlatformStore store;
    private final TransactionTemplate tx;
    private final WhiteLabelSettings settings;
    private final DomainNetwork network;
    private final PlatformAudit audit;

    public DomainRecheckService(WhiteLabelPlatformStore store,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager tm, WhiteLabelSettings settings,
            DomainNetwork network, PlatformAudit audit) {
        this.store = store;
        this.tx = new TransactionTemplate(tm);
        this.settings = settings;
        this.network = network;
        this.audit = audit;
    }

    public List<DomainRow> overview() {
        return tx.execute(st -> {
            List<DomainRow> rows = new java.util.ArrayList<>();
            for (TenantHost h : store.customDomains()) {
                CustomDomain d = h.domain();
                rows.add(new DomainRow(h.tenantId(), "CUSTOM_DOMAIN", d.hostname(), d.status(), d.certStatus(),
                        d.certExpiresAt(), d.lastCheckedAt(), d.lastError()));
            }
            for (TenantSender s : store.senderDomains()) {
                SenderDomain d = s.domain();
                rows.add(new DomainRow(s.tenantId(), "SENDER_DOMAIN", d.domain(), d.status(), null, null,
                        d.lastCheckedAt(), d.lastError()));
            }
            return rows;
        });
    }

    /** Checks every domain; DNS and TLS are asked outside any transaction, each result written on its own. */
    public Report recheck() {
        List<TenantSender> senders = tx.execute(st -> store.senderDomains());
        List<TenantHost> hosts = tx.execute(st -> store.customDomains());
        List<Change> changes = new java.util.ArrayList<>();
        for (TenantSender s : senders) {
            SenderDomain d = s.domain();
            try {
                SenderResult r = DomainChecks.sender(network, settings, d.domain(), d.token(), d.selector());
                String next = DomainChecks.nextSenderStatus(d.status(), r);
                tx.executeWithoutResult(st -> {
                    store.senderChecked(s.tenantId(), d.id(), next, r.ownership(), r.spf(), r.dkim(), r.error());
                    if (!next.equals(d.status())) {
                        audit.record("SENDER_DOMAIN_STATUS", s.tenantId(), Map.of("domain", d.domain(),
                                "from", d.status(), "to", next));
                    }
                });
                if (!next.equals(d.status())) {
                    changes.add(new Change(s.tenantId(), "SENDER_DOMAIN", d.domain(), d.status(), next));
                }
            } catch (RuntimeException e) {
                log.warn("Sender domain check of tenant {} failed: {}", s.tenantId(), e.toString());
            }
        }
        Instant now = Instant.now();
        for (TenantHost h : hosts) {
            CustomDomain d = h.domain();
            try {
                HostResult r = DomainChecks.host(network, settings, d.hostname(), d.token());
                HostState next = DomainChecks.nextHostState(d.status(), d.certStatus(), d.verifiedAt(), r, settings,
                        now);
                tx.executeWithoutResult(st -> {
                    store.hostChecked(h.tenantId(), d.id(), next.status(), next.certStatus(), next.certExpiresAt(),
                            r.error());
                    if (!next.status().equals(d.status()) || !next.certStatus().equals(d.certStatus())) {
                        audit.record("CUSTOM_DOMAIN_STATUS", h.tenantId(), Map.of("hostname", d.hostname(),
                                "from", d.status() + "/" + d.certStatus(),
                                "to", next.status() + "/" + next.certStatus()));
                    }
                });
                if (!next.status().equals(d.status())) {
                    changes.add(new Change(h.tenantId(), "CUSTOM_DOMAIN", d.hostname(), d.status(), next.status()));
                }
            } catch (RuntimeException e) {
                log.warn("Custom domain check of tenant {} failed: {}", h.tenantId(), e.toString());
            }
        }
        return new Report(senders.size(), hosts.size(), changes);
    }
}
