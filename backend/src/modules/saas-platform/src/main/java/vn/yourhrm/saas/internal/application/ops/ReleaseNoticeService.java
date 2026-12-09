package vn.yourhrm.saas.internal.application.ops;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.ReleaseNoticePublished;
import vn.yourhrm.saas.internal.domain.ops.NoticeRules;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformOutbox;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.ops.ReleaseNoticeStore;
import vn.yourhrm.saas.internal.infra.ops.ReleaseNoticeStore.Notice;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Release notes and maintenance notices (US-SAAS-073): an operator ({@code PLATFORM_OPS}) drafts a vi/en notice and
 * publishes it at least 3 working days before the release / window (NFR-SAAS-015; a shorter notice needs a written
 * reason, e.g. an emergency fix). A maintenance window outside 22:00–05:00 ICT or in the payroll days 25..5 is
 * warned about and published only once the warnings are acknowledged. Publication announces
 * {@code saas.ReleaseNoticePublished}; every tenant's users get it in-app and by e-mail, and see the banner.
 */
@Service
public class ReleaseNoticeService {

    public record Draft(String kind, String versionLabel, String titleVi, String titleEn, String bodyVi,
            String bodyEn, Instant startsAt, Instant endsAt) {
    }

    public record Publish(String shortNoticeReason, Boolean acknowledgeWarnings) {
    }

    private static final int MIN_WORKING_DAYS = 3;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ReleaseNoticeStore store;
    private final PlatformOutbox outbox;
    private final PlatformAudit audit;
    private final BusinessClock clock;

    public ReleaseNoticeService(ReleaseNoticeStore store, PlatformOutbox outbox, PlatformAudit audit,
            BusinessClock clock) {
        this.store = store;
        this.outbox = outbox;
        this.audit = audit;
        this.clock = clock;
    }

    @PlatformTransactional
    public Notice create(Draft d) {
        if (d == null || d.kind() == null || !List.of("RELEASE_NOTE", "MAINTENANCE").contains(d.kind())) {
            throw ApiException.unprocessable("invalid-kind", "kind is RELEASE_NOTE or MAINTENANCE");
        }
        if (blank(d.titleVi()) || blank(d.titleEn()) || blank(d.bodyVi()) || blank(d.bodyEn())) {
            throw ApiException.unprocessable("vi-en-required", "Title and text are required in Vietnamese and English");
        }
        if (d.startsAt() == null) {
            throw ApiException.unprocessable("starts-at-required", "startsAt (release time / window start) is required");
        }
        boolean maintenance = "MAINTENANCE".equals(d.kind());
        if (maintenance && (d.endsAt() == null || !d.endsAt().isAfter(d.startsAt()))) {
            throw ApiException.unprocessable("invalid-window", "A maintenance window needs endsAt after startsAt");
        }
        UUID id = store.insert(d.kind(), blank(d.versionLabel()) ? null : d.versionLabel().strip(),
                d.titleVi().strip(), d.titleEn().strip(), d.bodyVi().strip(), d.bodyEn().strip(), d.startsAt(),
                maintenance ? d.endsAt() : null, JSON.writeValueAsString(warnings(d.kind(), d.startsAt(),
                        d.endsAt())), PlatformContext.operatorId());
        return store.find(id, false).orElseThrow();
    }

    @PlatformTransactional
    public Notice publish(UUID id, Publish req) {
        Notice n = store.find(id, true).orElseThrow(() -> ApiException.notFound("release notice", id));
        if (!"DRAFT".equals(n.status())) {
            throw ApiException.conflict("invalid-status", "Notice is " + n.status() + ", not DRAFT");
        }
        Instant now = clock.now();
        if (!n.startsAt().isAfter(now)) {
            throw ApiException.unprocessable("notice-in-the-past", "The release / window has already started");
        }
        int lead = NoticeRules.workingDaysAhead(now, n.startsAt());
        String reason = req == null || blank(req.shortNoticeReason()) ? null : req.shortNoticeReason().strip();
        if (lead < MIN_WORKING_DAYS && reason == null) {
            throw ApiException.unprocessable("notice-too-late", "Only " + lead + " working day(s) ahead; publish "
                    + MIN_WORKING_DAYS + " working days before, or give a shortNoticeReason",
                    Map.of("workingDaysAhead", lead));
        }
        List<String> warnings = warnings(n.kind(), n.startsAt(), n.endsAt());
        if (!warnings.isEmpty() && (req == null || !Boolean.TRUE.equals(req.acknowledgeWarnings()))) {
            throw ApiException.unprocessable("warnings-not-acknowledged",
                    "The maintenance window has warnings " + warnings + "; acknowledge them to publish",
                    Map.of("warnings", warnings));
        }
        store.publish(id, JSON.writeValueAsString(warnings), lead < MIN_WORKING_DAYS ? reason : null,
                PlatformContext.operatorId());
        audit.append(null, "notice.Published", Map.of("noticeId", id.toString(), "kind", n.kind(),
                "workingDaysAhead", lead, "warnings", warnings));
        outbox.publish(new ReleaseNoticePublished(id, n.kind(), n.titleVi(), n.titleEn(), n.startsAt(), n.endsAt()));
        return store.find(id, false).orElseThrow();
    }

    @PlatformTransactional
    public Notice cancel(UUID id) {
        Notice n = store.find(id, true).orElseThrow(() -> ApiException.notFound("release notice", id));
        if ("CANCELLED".equals(n.status())) {
            return n;
        }
        store.cancel(id);
        audit.append(null, "notice.Cancelled", Map.of("noticeId", id.toString()));
        return store.find(id, false).orElseThrow();
    }

    @PlatformTransactional(readOnly = true)
    public List<Notice> all() {
        return store.all(200);
    }

    /** What a tenant user sees: maintenance banners until the window ends, release notes of the last 90 days. */
    @SaasTransactional(readOnly = true)
    public List<Notice> current() {
        return store.current();
    }

    /** The notices the signed-in user acknowledged, on every device (US-SAAS-073). */
    @SaasTransactional(readOnly = true)
    public List<UUID> acknowledgedByMe() {
        TenantContext ctx = TenantContext.current();
        return ctx.userAccountId() == null ? List.of() : store.acknowledged(ctx.tenantId(), ctx.userAccountId());
    }

    /** The signed-in user dismisses a published notice's banner; idempotent. */
    @SaasTransactional
    public List<UUID> acknowledge(UUID noticeId) {
        TenantContext ctx = TenantContext.current();
        if (ctx.userAccountId() == null) {
            throw ApiException.unprocessable("no-user-account", "Only a tenant user can acknowledge a notice");
        }
        if (!store.isPublished(noticeId)) {
            throw ApiException.notFound("Notice", noticeId);
        }
        store.acknowledge(ctx.tenantId(), noticeId, ctx.userAccountId());
        return store.acknowledged(ctx.tenantId(), ctx.userAccountId());
    }

    private static List<String> warnings(String kind, Instant start, Instant end) {
        return "MAINTENANCE".equals(kind) && end != null ? NoticeRules.maintenanceWarnings(start, end) : List.of();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
