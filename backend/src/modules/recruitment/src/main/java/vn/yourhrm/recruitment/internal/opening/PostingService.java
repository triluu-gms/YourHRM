package vn.yourhrm.recruitment.internal.opening;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.opening.ContentChecker.Finding;
import vn.yourhrm.recruitment.internal.opening.JobBoardConnector.PostingRequest;
import vn.yourhrm.recruitment.internal.opening.JobBoardConnector.Result;
import vn.yourhrm.recruitment.internal.opening.OpeningService.PostingView;
import vn.yourhrm.recruitment.internal.opening.OpeningStore.OpeningRow;
import vn.yourhrm.recruitment.internal.opening.OpeningStore.PostingRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Job postings (BR-REC-016, 018, 019). One live posting per opening and channel. Internal channels (career site,
 * internal board) publish at once; manual channels (Facebook, agency, e-mail inbox, other) are recorded with the URL
 * the recruiter posted to; job boards go through the {@link JobBoardConnector} port, and a failure leaves the posting
 * FAILED with the error and attempt count until the recruiter publishes it again. Publishing runs the
 * discriminatory-content check (BR-REC-018): findings block until the recruiter acknowledges them.
 */
@Service
public class PostingService {

    private static final Logger log = LoggerFactory.getLogger(PostingService.class);

    static final Set<String> INTERNAL = Set.of("CAREER_SITE", "INTERNAL_BOARD");
    static final Set<String> MANUAL = Set.of("FACEBOOK", "AGENCY", "OTHER", "EMAIL_INBOX");
    static final Set<String> BOARDS = Set.of("TOPCV", "VIETNAMWORKS", "ITVIEC", "LINKEDIN");

    public record PostingInput(String channel, String channelDetail, String url, Instant publishAt, Instant expireAt,
            BigDecimal costAmount, String currencyCode) {
    }

    private final OpeningStore store;
    private final ContentChecker checker;
    private final List<JobBoardConnector> connectors;
    private final AuthorizationService authz;
    private final AuditLog audit;

    public PostingService(OpeningStore store, ContentChecker checker, List<JobBoardConnector> connectors,
            AuthorizationService authz, AuditLog audit) {
        this.store = store;
        this.checker = checker;
        this.connectors = connectors;
        this.authz = authz;
        this.audit = audit;
    }

    @RecTransactional
    public PostingView create(UUID openingId, PostingInput in) {
        OpeningRow o = opening(openingId, true);
        String channel = in.channel() == null ? null : in.channel().strip().toUpperCase(Locale.ROOT);
        if (channel == null || !(INTERNAL.contains(channel) || MANUAL.contains(channel) || BOARDS.contains(channel))) {
            throw ApiException.unprocessable("invalid-channel", "Unknown posting channel " + in.channel());
        }
        if (Set.of("FILLED", "CLOSED", "CANCELLED").contains(o.status())) {
            throw ApiException.conflict("opening-final", "Opening " + o.code() + " is " + o.status());
        }
        String detail = in.channelDetail() == null || in.channelDetail().isBlank() ? null : in.channelDetail().strip();
        if ("OTHER".equals(channel) && detail == null) {
            throw ApiException.unprocessable("channel-detail-required", "Name the channel for an OTHER posting");
        }
        if (in.publishAt() != null && in.expireAt() != null && !in.expireAt().isAfter(in.publishAt())) {
            throw ApiException.unprocessable("invalid-window", "The posting expires after it is published");
        }
        if (in.costAmount() != null && in.costAmount().signum() < 0) {
            throw ApiException.unprocessable("invalid-cost", "The posting cost is not negative");
        }
        boolean duplicate = store.postingsOf(o.id()).stream().anyMatch(p -> p.live() && p.channel().equals(channel)
                && Objects.equals(p.channelDetail(), detail));
        if (duplicate) {
            throw ApiException.conflict("posting-exists",
                    "Opening " + o.code() + " already has a live " + channel + " posting");
        }
        UUID id = store.insertPosting(o.id(), channel, detail, null, blank(in.url()), in.publishAt(), in.expireAt(),
                in.costAmount(), in.currencyCode() == null ? "VND" : in.currencyCode());
        return OpeningService.posting(store.posting(id).orElseThrow());
    }

    /**
     * Publishes (or retries) a posting. The opening must be OPEN and its visibility must allow the channel; content
     * findings need {@code acknowledgeWarnings}. Returns the posting, FAILED when the board refused it.
     */
    @RecTransactional
    public PostingView publish(UUID postingId, boolean acknowledgeWarnings, String url) {
        PostingRow p = postingForUpdate(postingId);
        OpeningRow o = opening(p.openingId(), true);
        if (!Set.of("DRAFT", "FAILED", "UNPUBLISHED", "EXPIRED").contains(p.status())) {
            throw ApiException.conflict("posting-not-publishable", "The posting is " + p.status());
        }
        if (!"OPEN".equals(o.status())) {
            throw ApiException.conflict("opening-not-open",
                    "Opening " + o.code() + " is " + o.status() + ": only an open opening is posted");
        }
        checkVisibility(o, p.channel());
        List<Finding> findings = checker.check(o.titleVi(), o.titleEn(), o.jdVi(), o.jdEn(), o.requirements(),
                OpeningService.today());
        if (!findings.isEmpty() && !acknowledgeWarnings) {
            throw ApiException.unprocessable("discriminatory-content",
                    "The opening text has " + findings.size() + " possibly discriminatory term(s); review them and "
                            + "publish again with acknowledgeWarnings",
                    Map.of("findings", findings));
        }
        if (!p.live() && store.postingsOf(o.id()).stream().anyMatch(x -> x.live() && !x.id().equals(p.id())
                && x.channel().equals(p.channel()) && Objects.equals(x.channelDetail(), p.channelDetail()))) {
            throw ApiException.conflict("posting-exists", "Another live " + p.channel() + " posting exists");
        }
        Instant now = Instant.now();
        if (INTERNAL.contains(p.channel())) {
            store.published(p.id(), null, null, now);
        } else if (MANUAL.contains(p.channel())) {
            String u = blank(url) != null ? blank(url) : p.url();
            store.published(p.id(), null, u, now);
        } else {
            Result r = connector(p.channel()).map(c -> call(c, request(o, p))).orElseGet(() -> Result.failed(
                    "No adapter for " + p.channel() + ": publish it by hand and record it as a manual channel"));
            if (r.success()) {
                store.published(p.id(), r.externalId(), r.url(), now);
            } else {
                store.failed(p.id(), r.error());
            }
        }
        if (!findings.isEmpty()) {
            audit.record(new BusinessAction("ACKNOWLEDGE_CONTENT_WARNING", "rec", "job_posting", p.id(),
                    o.legalEntityId(), Map.of("opening", o.code(), "keywords",
                            String.join(",", findings.stream().map(Finding::keyword).distinct().toList()))));
        }
        return OpeningService.posting(store.posting(p.id()).orElseThrow());
    }

    @RecTransactional
    public PostingView unpublish(UUID postingId) {
        PostingRow p = postingForUpdate(postingId);
        opening(p.openingId(), true);
        if (!p.live()) {
            throw ApiException.conflict("posting-not-live", "The posting is " + p.status());
        }
        takeDown(p, "Unpublished by the recruiter");
        return OpeningService.posting(store.posting(p.id()).orElseThrow());
    }

    /** PUBLISHED postings past their expiry become EXPIRED (and come off the board). */
    @RecTransactional
    public int expireDue() {
        List<PostingRow> due = store.dueToExpire();
        for (PostingRow p : due) {
            boardDown(p);
            store.setPostingStatus(p.id(), "EXPIRED");
        }
        return due.size();
    }

    /** BR-REC-019: every live posting of the opening comes down (no permission check: the caller decided). */
    void takeDown(UUID openingId, String reason) {
        for (PostingRow p : store.postingsOf(openingId)) {
            if (p.live()) {
                takeDown(p, reason);
            }
        }
    }

    private void takeDown(PostingRow p, String reason) {
        boardDown(p);
        store.setPostingStatus(p.id(), "UNPUBLISHED");
        log.debug("Posting {} ({}) unpublished: {}", p.id(), p.channel(), reason);
    }

    /** A board that refuses the take-down keeps it UNPUBLISHED here; the failure is logged for a manual check. */
    private void boardDown(PostingRow p) {
        if (BOARDS.contains(p.channel()) && "PUBLISHED".equals(p.status()) && p.externalId() != null) {
            connector(p.channel()).ifPresent(c -> {
                Result r = call(() -> c.unpublish(TenantContext.current().tenantId(), p.channel(), p.externalId()));
                if (!r.success()) {
                    log.warn("Board {} did not take down posting {}: {}", p.channel(), p.id(), r.error());
                }
            });
        }
    }

    // ============================================================================================ helpers

    private static void checkVisibility(OpeningRow o, String channel) {
        boolean ok = switch (o.visibility()) {
            case "PUBLIC" -> true;
            case "INTERNAL" -> "INTERNAL_BOARD".equals(channel);
            default -> false; // REFERRAL_ONLY: shared by referral links, not posted (BR-REC-015)
        };
        if (!ok) {
            throw ApiException.conflict("visibility-forbids-channel",
                    "Opening " + o.code() + " is " + o.visibility() + ": it cannot be posted to " + channel);
        }
    }

    private Optional<JobBoardConnector> connector(String channel) {
        return connectors.stream().filter(c -> c.channels().contains(channel)).findFirst();
    }

    private static Result call(JobBoardConnector c, PostingRequest req) {
        return call(() -> c.publish(req));
    }

    private static Result call(java.util.function.Supplier<Result> s) {
        try {
            Result r = s.get();
            return r == null ? Result.failed("The board returned nothing") : r;
        } catch (RuntimeException e) {
            return Result.failed(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static PostingRequest request(OpeningRow o, PostingRow p) {
        return new PostingRequest(TenantContext.current().tenantId(), p.id(), p.channel(), o.code(), o.titleVi(),
                o.titleEn(), o.jdVi(), o.jdEn(), o.requirements(), o.jobLevelCode(), salaryText(o), p.publishAt(),
                p.expireAt());
    }

    /** What the public sees of the salary: the range, "Thỏa thuận" or nothing (BR-REC-016 salary display). */
    static String salaryText(OpeningRow o) {
        return switch (o.salaryDisplay()) {
            case "SHOW_RANGE" -> {
                if (o.salaryMin() == null && o.salaryMax() == null) {
                    yield "Thỏa thuận";
                }
                NumberFormat f = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN"));
                List<String> parts = new ArrayList<>();
                if (o.salaryMin() != null) {
                    parts.add(f.format(o.salaryMin()));
                }
                if (o.salaryMax() != null) {
                    parts.add(f.format(o.salaryMax()));
                }
                yield String.join(" - ", parts) + " " + (o.currencyCode() == null ? "VND" : o.currencyCode());
            }
            case "NEGOTIABLE" -> "Thỏa thuận";
            default -> null;
        };
    }

    private OpeningRow opening(UUID id, boolean write) {
        OpeningRow o = store.opening(id).orElseThrow(() -> ApiException.notFound("Job opening", id));
        String perm = write ? RecruitmentPermissions.POSTING_PUBLISH : RecruitmentPermissions.OPENING_VIEW;
        if (!authz.scopeFor(perm, OpeningService.today())
                .covers(o.legalEntityId(), o.orgUnitId(), o.location(), null)) {
            throw ApiException.notFound("Job opening", id);
        }
        return o;
    }

    private PostingRow postingForUpdate(UUID id) {
        return store.postingForUpdate(id).orElseThrow(() -> ApiException.notFound("Job posting", id));
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
