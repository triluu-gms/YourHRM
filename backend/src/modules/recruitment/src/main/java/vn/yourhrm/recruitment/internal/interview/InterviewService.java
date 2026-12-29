package vn.yourhrm.recruitment.internal.interview;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.api.HolidayCalendars;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.interview.SelectionContexts.SelectionContext;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Interview scheduling (P-REC-06; BR-REC-033 manual "M" and slot proposal "S", 034 slot selection, 035 reschedule /
 * cancel / no-show with history, 039 panels of active employees).
 *
 * <p>An interview is PROPOSED (no slot yet, possibly with proposed slots) or SCHEDULED; a reschedule keeps the old row
 * as RESCHEDULED and creates a new row pointing at it ({@code rescheduled_from_id}), so the history of an interview
 * is the chain of its rows. A SCHEDULED interview ends COMPLETED, NO_SHOW or CANCELLED.
 *
 * <p>Panel members are Core user accounts that are ACTIVE and linked to an employment (People employee directory via
 * Core's user directory, BR-REC-039). Holidays come from T&amp;A's published calendar (C27): a manual slot on a
 * holiday is allowed with a warning, proposed slots skip holidays. Busy time is Recruitment's own scheduled
 * interviews plus the {@link CalendarConnector}.
 */
@Service
public class InterviewService {

    static final Set<String> TYPES = Set.of("ONSITE", "PHONE", "VIDEO");
    static final Set<String> ROLES = Set.of("LEAD", "INTERVIEWER", "OBSERVER");
    static final Set<String> RESPONSES = Set.of("ACCEPTED", "DECLINED", "TENTATIVE");
    private static final int MAX_PANEL = 12;
    private static final int MAX_SLOTS = 20;
    private static final int MAX_SLOT_DAYS = 31;
    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    public record PanelInput(UUID userAccountId, String panelRole) {
    }

    public record Slot(Instant start, Instant end) {
    }

    /**
     * @param durationMinutes used when {@code endAt} is not given (default 60)
     * @param proposedSlots   for a PROPOSED interview (no {@code startAt}): slots the candidate may choose from
     */
    public record CreateCommand(UUID applicationId, Integer roundNo, String interviewType, Instant startAt,
            Instant endAt, Integer durationMinutes, String locationText, String meetingUrl,
            String scorecardTemplateCode, List<PanelInput> panel, List<Slot> proposedSlots) {
    }

    public record Warning(String code, String message, Map<String, Object> details) {
    }

    public record PanelView(UUID id, UUID userAccountId, UUID employmentId, String displayName, String panelRole,
            String responseStatus, String scorecardStatus) {
    }

    public record InterviewView(UUID id, UUID applicationId, UUID candidateId, String candidateName,
            String openingTitle, int roundNo, String interviewType, Instant scheduledStartAt, Instant scheduledEndAt,
            String tzName, String locationText, String meetingUrl, String scorecardTemplateCode,
            Instant scorecardDueAt, UUID rescheduledFromId, String status, String cancelReasonCode,
            Instant completedAt, List<Slot> proposedSlots, List<PanelView> panel) {
    }

    public record Outcome(InterviewView interview, List<Warning> warnings) {
    }

    private final RecDb db;
    private final SelectionContexts contexts;
    private final ObjectProvider<TenantUserDirectory> users;
    private final ObjectProvider<HolidayCalendars> holidays;
    private final CalendarConnector calendar;
    private final Notifications notifications;
    private final CandidateMessages candidates;
    private final SelectionCatalogues catalogues;
    private final BusinessClock clock;
    private final JsonMapper json;
    private final SelectionPortal portal;

    InterviewService(RecDb db, SelectionContexts contexts, ObjectProvider<TenantUserDirectory> users,
            ObjectProvider<HolidayCalendars> holidays, CalendarConnector calendar, Notifications notifications,
            CandidateMessages candidates, SelectionCatalogues catalogues, BusinessClock clock, JsonMapper json,
            SelectionPortal portal) {
        this.portal = portal;
        this.db = db;
        this.contexts = contexts;
        this.users = users;
        this.holidays = holidays;
        this.calendar = calendar;
        this.notifications = notifications;
        this.candidates = candidates;
        this.catalogues = catalogues;
        this.clock = clock;
        this.json = json;
    }

    // ============================================================================================ commands

    @RecTransactional
    public Outcome create(CreateCommand c) {
        SelectionContext ctx = contexts.require(c.applicationId(), RecruitmentPermissions.INTERVIEW_MANAGE);
        requireActive(ctx);
        String type = upper(c.interviewType());
        if (!TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-interview-type", "The interview type is ONSITE, PHONE or VIDEO");
        }
        List<DirectoryUser> panel = validPanel(c.panel());
        Slot slot = slot(c.startAt(), c.endAt(), c.durationMinutes());
        List<Slot> proposed = slot == null ? validSlots(c.proposedSlots()) : List.of();
        int round = c.roundNo() != null ? c.roundNo() : nextRound(ctx.applicationId());
        if (round < 1) {
            throw ApiException.unprocessable("invalid-round", "The round number starts at 1");
        }
        List<Warning> warnings = new ArrayList<>();
        if (slot != null) {
            warnings.addAll(checkSlot(ctx, slot, ids(panel), null));
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into rec.interview (tenant_id, id, application_id, round_no, interview_type,
                               scheduled_start_at, scheduled_end_at, location_text, meeting_url, scorecard_template_code,
                               scorecard_due_at, status, proposed_slots, created_by, updated_by)
                        values (:t, :id, :app, :round, :type, :start, :end, :loc, :url, :tpl, :due, :status,
                                cast(:slots as jsonb), :u, :u)""")
                .param("t", SelectionContexts.tenant()).param("id", id).param("app", ctx.applicationId())
                .param("round", round).param("type", type)
                .param("start", slot == null ? null : ts(slot.start())).param("end", slot == null ? null : ts(slot.end()))
                .param("loc", blank(c.locationText())).param("url", blank(c.meetingUrl()))
                .param("tpl", blank(c.scorecardTemplateCode()))
                .param("due", slot == null ? null : ts(due(ctx, slot.end())))
                .param("status", slot == null ? "PROPOSED" : "SCHEDULED")
                .param("slots", json.writeValueAsString(proposed)).param("u", SelectionContexts.currentUser())
                .update();
        insertPanel(id, panel, rolesOf(c.panel()));
        if (slot == null && !proposed.isEmpty()) {
            offerSlots(id, ctx, proposed);
        }
        if (slot != null) {
            onScheduled(id, ctx, slot, "VIDEO".equals(type) && blank(c.meetingUrl()) == null,
                    SelectionCatalogues.INTERVIEW_SCHEDULED);
        }
        return new Outcome(view(id), warnings);
    }

    /**
     * Gives a PROPOSED interview its slot, or moves a SCHEDULED one: the old row becomes RESCHEDULED and a new row
     * takes the slot, with the same panel (answers reset to PENDING) (BR-REC-035).
     */
    @RecTransactional
    public Outcome reschedule(UUID interviewId, Instant startAt, Instant endAt, Integer durationMinutes) {
        Row r = row(interviewId);
        SelectionContext ctx = contexts.require(r.applicationId(), RecruitmentPermissions.INTERVIEW_MANAGE);
        requireActive(ctx);
        Slot slot = slot(startAt, endAt, durationMinutes);
        if (slot == null) {
            throw ApiException.unprocessable("slot-required", "The new start time is required");
        }
        if ("PROPOSED".equals(r.status())) {
            List<Warning> warnings = checkSlot(ctx, slot, panelUsers(interviewId), interviewId);
            scheduleProposed(r, ctx, slot);
            return new Outcome(view(interviewId), warnings);
        }
        if (!"SCHEDULED".equals(r.status())) {
            throw ApiException.conflict("interview-not-reschedulable", "Only a proposed or scheduled interview can be "
                    + "rescheduled (status " + r.status() + ")");
        }
        List<UUID> panel = panelUsers(interviewId);
        List<Warning> warnings = checkSlot(ctx, slot, panel, interviewId);
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into rec.interview (tenant_id, id, application_id, round_no, interview_type,
                               scheduled_start_at, scheduled_end_at, tz_name, location_text, meeting_url,
                               scorecard_template_code, scorecard_due_at, rescheduled_from_id, status, created_by,
                               updated_by)
                        select tenant_id, :id, application_id, round_no, interview_type, :s, :e, tz_name, location_text,
                               meeting_url, scorecard_template_code, :due, id, 'SCHEDULED', :u, :u
                          from rec.interview where tenant_id = :t and id = :old""")
                .param("id", id).param("s", ts(slot.start())).param("e", ts(slot.end()))
                .param("due", ts(due(ctx, slot.end()))).param("u", SelectionContexts.currentUser())
                .param("t", SelectionContexts.tenant()).param("old", interviewId).update();
        db.jdbc().sql("""
                        insert into rec.interview_panel (tenant_id, id, interview_id, user_account_id, employment_id,
                               panel_role, created_at, created_by, updated_by)
                        select tenant_id, sys.uuid_v7(), :id, user_account_id, employment_id, panel_role, created_at,
                               :u, :u
                          from rec.interview_panel where tenant_id = :t and interview_id = :old""")
                .param("id", id).param("u", SelectionContexts.currentUser()).param("t", SelectionContexts.tenant())
                .param("old", interviewId).update();
        setStatus(interviewId, "RESCHEDULED", null);
        calendar.cancelEvent(interviewId, r.eventRefs());
        onScheduled(id, ctx, slot, false, SelectionCatalogues.INTERVIEW_RESCHEDULED);
        return new Outcome(view(id), warnings);
    }

    @RecTransactional
    public InterviewView cancel(UUID interviewId, String reasonCode) {
        Row r = row(interviewId);
        SelectionContext ctx = contexts.require(r.applicationId(), RecruitmentPermissions.INTERVIEW_MANAGE);
        if (!Set.of("PROPOSED", "SCHEDULED").contains(r.status())) {
            throw ApiException.conflict("interview-not-cancellable", "Only a proposed or scheduled interview can be "
                    + "cancelled (status " + r.status() + ")");
        }
        String reason = blank(reasonCode);
        if (reason == null) {
            throw ApiException.unprocessable("reason-required", "A cancellation reason code is required");
        }
        setStatus(interviewId, "CANCELLED", reason.toUpperCase(java.util.Locale.ROOT));
        calendar.cancelEvent(interviewId, r.eventRefs());
        if ("SCHEDULED".equals(r.status())) {
            notifyPanel(interviewId, ctx, r.roundNo(), null, SelectionCatalogues.INTERVIEW_CANCELLED);
            candidates.send(ctx.candidateId(), SelectionCatalogues.INTERVIEW_CANCELLED, Map.of("interviewId",
                    interviewId));
        }
        return view(interviewId);
    }

    /** The candidate (default) or the panel did not attend (BR-REC-035). Only once the slot has started. */
    @RecTransactional
    public InterviewView noShow(UUID interviewId, String party) {
        Row r = row(interviewId);
        contexts.require(r.applicationId(), RecruitmentPermissions.INTERVIEW_MANAGE);
        requireStarted(r, "NO_SHOW");
        String who = party == null || party.isBlank() ? "CANDIDATE" : upper(party);
        if (!Set.of("CANDIDATE", "PANEL").contains(who)) {
            throw ApiException.unprocessable("invalid-party", "The absent party is CANDIDATE or PANEL");
        }
        setStatus(interviewId, "NO_SHOW", "NO_SHOW_" + who);
        return view(interviewId);
    }

    @RecTransactional
    public InterviewView complete(UUID interviewId) {
        Row r = row(interviewId);
        contexts.require(r.applicationId(), RecruitmentPermissions.INTERVIEW_MANAGE);
        requireStarted(r, "COMPLETED");
        db.jdbc().sql("""
                        update rec.interview set status = 'COMPLETED', completed_at = now(), updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("u", SelectionContexts.currentUser()).param("t", SelectionContexts.tenant())
                .param("id", interviewId).update();
        return view(interviewId);
    }

    /** The current user answers the invitation of an interview they are on the panel of. */
    @RecTransactional
    public InterviewView respond(UUID interviewId, String response) {
        Row r = row(interviewId);
        String answer = upper(response);
        if (!RESPONSES.contains(answer)) {
            throw ApiException.unprocessable("invalid-response", "The answer is ACCEPTED, DECLINED or TENTATIVE");
        }
        int n = db.jdbc().sql("""
                        update rec.interview_panel set response_status = :r, updated_by = :u, version = version + 1
                         where tenant_id = :t and interview_id = :id and user_account_id = :u""")
                .param("r", answer).param("u", SelectionContexts.currentUser()).param("t", SelectionContexts.tenant())
                .param("id", r.id()).update();
        if (n == 0) {
            throw ApiException.notFound("interview", interviewId);
        }
        return view(interviewId);
    }

    /** Stores the slots a candidate may choose from on a PROPOSED interview (BR-REC-034). */
    @RecTransactional
    public InterviewView proposeSlots(UUID interviewId, List<Slot> slots) {
        Row r = row(interviewId);
        SelectionContext ctx = contexts.require(r.applicationId(), RecruitmentPermissions.INTERVIEW_MANAGE);
        if (!"PROPOSED".equals(r.status())) {
            throw ApiException.conflict("interview-not-proposed", "Slots are proposed for an interview without a slot");
        }
        List<Slot> valid = validSlots(slots);
        if (valid.isEmpty()) {
            throw ApiException.unprocessable("slots-required", "At least one slot is required");
        }
        db.jdbc().sql("""
                        update rec.interview set proposed_slots = cast(:s as jsonb), updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("s", json.writeValueAsString(valid)).param("u", SelectionContexts.currentUser())
                .param("t", SelectionContexts.tenant()).param("id", interviewId).update();
        offerSlots(interviewId, ctx, valid);
        return view(interviewId);
    }

    /**
     * The candidate's choice among the proposed slots (BR-REC-034) recorded by the recruiter (e.g. agreed by phone);
     * the candidate picks it themselves through the portal ({@link #selectSlotFromPortal}). The interview becomes
     * SCHEDULED with a calendar event and video link.
     */
    @RecTransactional
    public Outcome selectSlot(UUID interviewId, Instant start) {
        Row r = row(interviewId);
        contexts.require(r.applicationId(), RecruitmentPermissions.INTERVIEW_MANAGE);
        Slot chosen = r.proposedSlots().stream().filter(s -> s.start().equals(start)).findFirst()
                .orElseThrow(() -> ApiException.unprocessable("slot-not-proposed", "The slot was not proposed"));
        return reschedule(interviewId, chosen.start(), chosen.end(), null);
    }

    /**
     * A new portal link (purpose INTERVIEW) for the candidate of a PROPOSED interview, for the recruiter to pass on
     * (D-rec-dev3-02); valid until the last proposed slot starts.
     */
    @RecTransactional
    public String portalLink(UUID interviewId) {
        Row r = row(interviewId);
        SelectionContext ctx = contexts.require(r.applicationId(), RecruitmentPermissions.INTERVIEW_MANAGE);
        if (!"PROPOSED".equals(r.status()) || r.proposedSlots().isEmpty()) {
            throw ApiException.conflict("interview-not-proposed", "The interview has no proposed slots to choose from");
        }
        return portal.issueLink(ctx.candidateId(), ctx.applicationId(), ctx.legalEntityId(), SelectionPortal.INTERVIEW,
                lastStart(r.proposedSlots()));
    }

    // ============================================================================================ candidate portal

    /** An interview as its candidate sees it in the portal: no panel, no scorecards; future slots only. */
    public record PortalInterview(UUID id, String openingTitle, int roundNo, String interviewType, String status,
            Instant scheduledStartAt, Instant scheduledEndAt, String locationText, String meetingUrl,
            List<Slot> proposedSlots) {
    }

    /**
     * The PROPOSED and upcoming SCHEDULED interviews of the portal link's application (D-rec-dev3-02). Inside the
     * portal's Recruitment transaction; the link authorised the caller for this application only.
     */
    public List<PortalInterview> forPortal(UUID applicationId) {
        return db.jdbc().sql("""
                        select id from rec.interview where tenant_id = :t and application_id = :a
                           and (status = 'PROPOSED' or (status = 'SCHEDULED' and scheduled_end_at > :now))
                         order by round_no, created_at""")
                .param("t", SelectionContexts.tenant()).param("a", applicationId).param("now", ts(clock.now()))
                .query(UUID.class).list().stream().map(id -> portalView(row(id))).toList();
    }

    /**
     * The candidate of the link picks one of the proposed slots (BR-REC-034, D-rec-dev3-02): the interview becomes
     * SCHEDULED as when a recruiter records the choice. An interview of another application is unknown (404); a slot
     * that was not proposed is refused (422), as is one a panelist has meanwhile been booked into (409
     * {@code slot-no-longer-free}). Inside the portal's Recruitment transaction.
     */
    public PortalInterview selectSlotFromPortal(UUID applicationId, UUID interviewId, Instant start) {
        Row r = db.jdbc().sql("select application_id from rec.interview where tenant_id = :t and id = :id")
                .param("t", SelectionContexts.tenant()).param("id", interviewId).query(UUID.class).optional()
                .filter(applicationId::equals).map(a -> row(interviewId))
                .orElseThrow(() -> ApiException.notFound("interview", interviewId));
        if (!"PROPOSED".equals(r.status())) {
            throw ApiException.conflict("interview-not-proposed", "The interview has no slot to choose any more");
        }
        SelectionContext ctx = contexts.find(applicationId).orElseThrow();
        requireActive(ctx);
        Slot chosen = r.proposedSlots().stream().filter(s -> s.start().equals(start)).findFirst()
                .orElseThrow(() -> ApiException.unprocessable("slot-not-proposed", "The slot was not proposed"));
        Slot slot = slot(chosen.start(), chosen.end(), null);
        if (checkSlot(ctx, slot, panelUsers(interviewId), interviewId).stream()
                .anyMatch(w -> "panel-busy".equals(w.code()))) {
            throw ApiException.conflict("slot-no-longer-free", "This slot is no longer free; choose another one");
        }
        scheduleProposed(r, ctx, slot);
        return portalView(row(interviewId));
    }

    private PortalInterview portalView(Row r) {
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        String loc = db.jdbc().sql("select location_text from rec.interview where tenant_id = :t and id = :id")
                .param("t", SelectionContexts.tenant()).param("id", r.id()).query(String.class).optional()
                .orElse(null);
        Instant now = clock.now();
        List<Slot> open = "PROPOSED".equals(r.status())
                ? r.proposedSlots().stream().filter(s -> s.start().isAfter(now)).toList() : List.of();
        return new PortalInterview(r.id(), ctx.openingTitle(), r.roundNo(), r.interviewType(), r.status(), r.start(),
                r.end(), loc, r.meetingUrl(), open);
    }

    /**
     * Slots were proposed: when the tenant has a template for the candidate's slot-choice invitation
     * ({@code INTERVIEW_SLOTS_PROPOSED}, D-rec-r2-dev3-06), a portal link to pick one is issued and sent with it
     * ({@code {{portalLink}}}, D-rec-dev3-02). The confirmation ({@code INTERVIEW_SCHEDULED}) goes out once a slot is
     * chosen.
     */
    private void offerSlots(UUID interviewId, SelectionContext ctx, List<Slot> slots) {
        if (slots.isEmpty() || !candidates.configured(SelectionCatalogues.INTERVIEW_SLOTS_PROPOSED)) {
            return;
        }
        String link = portal.issueLink(ctx.candidateId(), ctx.applicationId(), ctx.legalEntityId(),
                SelectionPortal.INTERVIEW, lastStart(slots));
        candidates.send(ctx.candidateId(), SelectionCatalogues.INTERVIEW_SLOTS_PROPOSED,
                Map.of("interviewId", interviewId, "portalLink", link));
    }

    private static Instant lastStart(List<Slot> slots) {
        return slots.stream().map(Slot::start).max(Instant::compareTo).orElseThrow();
    }

    /** A PROPOSED interview gets its slot: SCHEDULED, calendar event, panel and candidate told. */
    private void scheduleProposed(Row r, SelectionContext ctx, Slot slot) {
        db.jdbc().sql("""
                        update rec.interview set scheduled_start_at = :s, scheduled_end_at = :e,
                               scorecard_due_at = :due, status = 'SCHEDULED', updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", ts(slot.start())).param("e", ts(slot.end())).param("due", ts(due(ctx, slot.end())))
                .param("u", SelectionContexts.currentUser()).param("t", SelectionContexts.tenant())
                .param("id", r.id()).update();
        onScheduled(r.id(), ctx, slot, "VIDEO".equals(r.interviewType()) && r.meetingUrl() == null,
                SelectionCatalogues.INTERVIEW_SCHEDULED);
    }

    // ============================================================================================ queries

    @RecTransactional(readOnly = true)
    public List<InterviewView> forApplication(UUID applicationId) {
        contexts.require(applicationId, RecruitmentPermissions.INTERVIEW_VIEW);
        return db.jdbc().sql("""
                        select id from rec.interview where tenant_id = :t and application_id = :a
                         order by round_no, created_at""")
                .param("t", SelectionContexts.tenant()).param("a", applicationId).query(UUID.class).list().stream()
                .map(this::view).toList();
    }

    /** An interview for the recruiter in scope, or for a member of its panel. */
    @RecTransactional(readOnly = true)
    public InterviewView get(UUID interviewId) {
        Row r = row(interviewId);
        requireViewer(r);
        return view(interviewId);
    }

    /** The chain of rows of a rescheduled interview, oldest first (BR-REC-035 history). */
    @RecTransactional(readOnly = true)
    public List<InterviewView> history(UUID interviewId) {
        Row r = row(interviewId);
        requireViewer(r);
        List<UUID> chain = db.jdbc().sql("""
                        with recursive back(id, prev, depth) as (
                            select id, rescheduled_from_id, 0 from rec.interview where tenant_id = :t and id = :id
                          union all
                            select i.id, i.rescheduled_from_id, b.depth + 1 from rec.interview i
                              join back b on i.id = b.prev where i.tenant_id = :t),
                        fwd(id, depth) as (
                            select id, 0 from rec.interview where tenant_id = :t and id = :id
                          union all
                            select i.id, f.depth + 1 from rec.interview i join fwd f on i.rescheduled_from_id = f.id
                             where i.tenant_id = :t)
                        select id from (select id, -depth as ord from back union select id, depth from fwd) x
                         order by ord""")
                .param("t", SelectionContexts.tenant()).param("id", interviewId).query(UUID.class).list();
        return chain.stream().distinct().map(this::view).toList();
    }

    /** Interviews the current user is on the panel of (P13 "interviews to attend"), from {@code from} on. */
    @RecTransactional(readOnly = true)
    public List<InterviewView> mine(Instant from) {
        UUID me = SelectionContexts.currentUser();
        return db.jdbc().sql("""
                        select i.id from rec.interview i
                          join rec.interview_panel p on p.tenant_id = i.tenant_id and p.interview_id = i.id
                         where i.tenant_id = :t and p.user_account_id = :u
                           and i.status in ('PROPOSED','SCHEDULED','COMPLETED')
                           and (i.scheduled_end_at is null or i.scheduled_end_at >= :from or
                                (i.status = 'COMPLETED' and not exists (select 1 from rec.scorecard s
                                   where s.tenant_id = p.tenant_id and s.interview_panel_id = p.id
                                     and s.status = 'SUBMITTED') and p.panel_role <> 'OBSERVER'))
                         order by i.scheduled_start_at nulls last""")
                .param("t", SelectionContexts.tenant()).param("u", me).param("from", ts(from)).query(UUID.class).list()
                .stream().map(this::view).toList();
    }

    /**
     * Free slots of {@code durationMinutes} on the working days (Monday-Friday, not a T&amp;A holiday of the
     * requisition's legal entity / location) of [{@code from}, {@code to}], between {@code dayStart} and
     * {@code dayEnd} local time (default: the tenant's {@code rec.interview_working_hours}, 08:00-17:30,
     * D-rec-dev3-06), when no panelist is busy (BR-REC-033 "S"). At most 20 slots.
     */
    @RecTransactional(readOnly = true)
    public List<Slot> freeSlots(UUID applicationId, List<UUID> panelUserIds, LocalDate from, LocalDate to,
            int durationMinutes, LocalTime dayStart, LocalTime dayEnd) {
        SelectionContext ctx = contexts.require(applicationId, RecruitmentPermissions.INTERVIEW_MANAGE);
        if (from == null || to == null || to.isBefore(from) || from.plusDays(MAX_SLOT_DAYS).isBefore(to)) {
            throw ApiException.unprocessable("invalid-range", "Give a date range of at most " + MAX_SLOT_DAYS
                    + " days");
        }
        if (durationMinutes < 15 || durationMinutes > 480) {
            throw ApiException.unprocessable("invalid-duration", "The duration is 15 to 480 minutes");
        }
        LocalTime[] hours = catalogues.interviewWorkingHours(ctx.legalEntityId());
        LocalTime open = dayStart == null ? hours[0] : dayStart;
        LocalTime close = dayEnd == null ? hours[1] : dayEnd;
        ZoneId zone = BusinessClock.VIETNAM;
        Instant rangeStart = from.atStartOfDay(zone).toInstant();
        Instant rangeEnd = to.plusDays(1).atStartOfDay(zone).toInstant();
        List<UUID> panel = panelUserIds == null ? List.of() : panelUserIds.stream().filter(Objects::nonNull)
                .distinct().toList();
        List<CalendarConnector.Busy> busy = new ArrayList<>(ownBusy(panel, rangeStart, rangeEnd, null));
        calendar.freeBusy(panel, rangeStart, rangeEnd).values().forEach(busy::addAll);
        Set<LocalDate> off = holidayDates(ctx, from, to);
        Instant now = clock.now();
        List<Slot> out = new ArrayList<>();
        Duration len = Duration.ofMinutes(durationMinutes);
        for (LocalDate d = from; !d.isAfter(to) && out.size() < MAX_SLOTS; d = d.plusDays(1)) {
            if (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY || off.contains(d)) {
                continue;
            }
            Instant dayClose = d.atTime(close).atZone(zone).toInstant();
            for (Instant s = d.atTime(open).atZone(zone).toInstant(); !s.plus(len).isAfter(dayClose)
                    && out.size() < MAX_SLOTS; s = s.plus(Duration.ofMinutes(30))) {
                Instant e = s.plus(len);
                Instant start = s;
                if (start.isBefore(now) || busy.stream().anyMatch(b -> b.start().isBefore(e) && start.isBefore(b.end()))) {
                    continue;
                }
                out.add(new Slot(start, e));
            }
        }
        return out;
    }

    // ============================================================================================ internals

    record Row(UUID id, UUID applicationId, int roundNo, String interviewType, Instant start, Instant end,
            String meetingUrl, String status, Map<String, String> eventRefs, List<Slot> proposedSlots) {
    }

    Row row(UUID interviewId) {
        return db.jdbc().sql("""
                        select id, application_id, round_no, interview_type, scheduled_start_at, scheduled_end_at,
                               meeting_url, status, calendar_event_refs::text, proposed_slots::text
                          from rec.interview where tenant_id = :t and id = :id""")
                .param("t", SelectionContexts.tenant()).param("id", interviewId)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getString(4), instant(rs.getTimestamp(5)), instant(rs.getTimestamp(6)), rs.getString(7),
                        rs.getString(8), json.readValue(rs.getString(9), new TypeReference<Map<String, String>>() {
                        }), slots(rs.getString(10))))
                .optional().orElseThrow(() -> ApiException.notFound("interview", interviewId));
    }

    /** Recruiters in scope, or the members of the interview's panel (even outside the org scope). */
    void requireViewer(Row r) {
        SelectionContext ctx = contexts.find(r.applicationId())
                .orElseThrow(() -> ApiException.notFound("interview", r.id()));
        if (!contexts.can(RecruitmentPermissions.INTERVIEW_VIEW, ctx) && !onPanel(r.id())) {
            throw ApiException.notFound("interview", r.id());
        }
    }

    boolean onPanel(UUID interviewId) {
        return db.jdbc().sql("""
                        select exists (select 1 from rec.interview_panel where tenant_id = :t and interview_id = :id
                                          and user_account_id = :u)""")
                .param("t", SelectionContexts.tenant()).param("id", interviewId)
                .param("u", SelectionContexts.currentUser()).query(Boolean.class).single();
    }

    InterviewView view(UUID id) {
        Row r = row(id);
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        record Head(String tz, String loc, String tpl, Instant due, UUID from, String cancel, Instant completed) {
        }
        Head h = db.jdbc().sql("""
                        select tz_name, location_text, scorecard_template_code, scorecard_due_at, rescheduled_from_id,
                               cancel_reason_code, completed_at from rec.interview where tenant_id = :t and id = :id""")
                .param("t", SelectionContexts.tenant()).param("id", id)
                .query((rs, n) -> new Head(rs.getString(1), rs.getString(2), rs.getString(3),
                        instant(rs.getTimestamp(4)), rs.getObject(5, UUID.class), rs.getString(6),
                        instant(rs.getTimestamp(7))))
                .single();
        record P(UUID id, UUID user, UUID employment, String role, String response, String scorecard) {
        }
        List<P> rows = db.jdbc().sql("""
                        select p.id, p.user_account_id, p.employment_id, p.panel_role, p.response_status, s.status
                          from rec.interview_panel p
                          left join rec.scorecard s on s.tenant_id = p.tenant_id and s.interview_panel_id = p.id
                         where p.tenant_id = :t and p.interview_id = :id order by p.created_at, p.id""")
                .param("t", SelectionContexts.tenant()).param("id", id)
                .query((rs, n) -> new P(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getString(6)))
                .list();
        Map<UUID, String> names = names(rows.stream().map(P::user).toList());
        List<PanelView> panel = rows.stream().map(p -> new PanelView(p.id(), p.user(), p.employment(),
                names.get(p.user()), p.role(), p.response(), p.scorecard() == null ? "NONE" : p.scorecard())).toList();
        return new InterviewView(r.id(), r.applicationId(), ctx.candidateId(), ctx.candidateName(), ctx.openingTitle(),
                r.roundNo(), r.interviewType(), r.start(), r.end(), h.tz(), h.loc(), r.meetingUrl(), h.tpl(), h.due(),
                h.from(), r.status(), h.cancel(), h.completed(), r.proposedSlots(), panel);
    }

    Map<UUID, String> names(Collection<UUID> userIds) {
        TenantUserDirectory dir = users.getIfAvailable();
        Map<UUID, String> out = new HashMap<>();
        if (dir == null || userIds.isEmpty()) {
            return out;
        }
        dir.findAll(SelectionContexts.tenant(), userIds).forEach(u -> out.put(u.userAccountId(),
                u.displayName() != null ? u.displayName() : u.login()));
        return out;
    }

    private void requireActive(SelectionContext ctx) {
        if (!"ACTIVE".equals(ctx.applicationStatus())) {
            throw ApiException.conflict("application-not-active", "The application is " + ctx.applicationStatus()
                    + "; interviews are scheduled for active applications");
        }
    }

    private void requireStarted(Row r, String target) {
        if (!"SCHEDULED".equals(r.status())) {
            throw ApiException.conflict("interview-not-scheduled", "Only a scheduled interview can become " + target
                    + " (status " + r.status() + ")");
        }
        if (r.start() != null && r.start().isAfter(clock.now())) {
            throw ApiException.conflict("interview-not-started", "The interview has not started yet");
        }
    }

    /** BR-REC-039: every panelist is an ACTIVE Core user linked to an employment; at least one is not an observer. */
    private List<DirectoryUser> validPanel(List<PanelInput> panel) {
        if (panel == null || panel.isEmpty()) {
            throw ApiException.unprocessable("panel-required", "The panel needs at least one interviewer");
        }
        if (panel.size() > MAX_PANEL) {
            throw ApiException.unprocessable("panel-too-large", "A panel has at most " + MAX_PANEL + " members");
        }
        Set<UUID> seen = new HashSet<>();
        boolean evaluator = false;
        for (PanelInput p : panel) {
            if (p == null || p.userAccountId() == null || !seen.add(p.userAccountId())) {
                throw ApiException.unprocessable("invalid-panel", "Every panelist is a distinct user account");
            }
            String role = p.panelRole() == null ? "INTERVIEWER" : upper(p.panelRole());
            if (!ROLES.contains(role)) {
                throw ApiException.unprocessable("invalid-panel-role", "The panel role is LEAD, INTERVIEWER or "
                        + "OBSERVER");
            }
            evaluator |= !"OBSERVER".equals(role);
        }
        if (!evaluator) {
            throw ApiException.unprocessable("panel-required", "The panel needs at least one interviewer");
        }
        TenantUserDirectory dir = users.getIfAvailable();
        Map<UUID, DirectoryUser> found = new HashMap<>();
        if (dir != null) {
            dir.findAll(SelectionContexts.tenant(), seen).forEach(u -> found.put(u.userAccountId(), u));
        }
        List<DirectoryUser> out = new ArrayList<>();
        for (PanelInput p : panel) {
            DirectoryUser u = found.get(p.userAccountId());
            if (u == null || !"ACTIVE".equals(u.status()) || u.employmentId() == null) {
                throw ApiException.unprocessable("panelist-not-active-employee", "Panelists are active employees with"
                        + " a user account (BR-REC-039)", Map.of("userAccountId", p.userAccountId()));
            }
            out.add(u);
        }
        return out;
    }

    private static Map<UUID, String> rolesOf(List<PanelInput> panel) {
        Map<UUID, String> out = new LinkedHashMap<>();
        panel.forEach(p -> out.put(p.userAccountId(), p.panelRole() == null ? "INTERVIEWER" : upper(p.panelRole())));
        return out;
    }

    /** Keeps the panel in the order given: each row gets its own clock time (the views sort by created_at). */
    private void insertPanel(UUID interviewId, List<DirectoryUser> panel, Map<UUID, String> roles) {
        for (DirectoryUser u : panel) {
            db.jdbc().sql("""
                            insert into rec.interview_panel (tenant_id, id, interview_id, user_account_id, employment_id,
                                   panel_role, created_at, created_by, updated_by)
                            values (:t, :id, :i, :u, :e, :r, clock_timestamp(), :by, :by)""")
                    .param("t", SelectionContexts.tenant()).param("id", Ids.newId()).param("i", interviewId)
                    .param("u", u.userAccountId()).param("e", u.employmentId()).param("r", roles.get(u.userAccountId()))
                    .param("by", SelectionContexts.currentUser()).update();
        }
    }

    List<UUID> panelUsers(UUID interviewId) {
        return db.jdbc().sql("select user_account_id from rec.interview_panel where tenant_id = :t and interview_id = :i")
                .param("t", SelectionContexts.tenant()).param("i", interviewId).query(UUID.class).list();
    }

    private Slot slot(Instant start, Instant end, Integer durationMinutes) {
        if (start == null) {
            if (end != null) {
                throw ApiException.unprocessable("slot-required", "An end time needs a start time");
            }
            return null;
        }
        Instant e = end != null ? end : start.plus(Duration.ofMinutes(durationMinutes == null ? 60 : durationMinutes));
        if (!e.isAfter(start) || Duration.between(start, e).toHours() > 12) {
            throw ApiException.unprocessable("invalid-slot", "The interview ends after it starts, within 12 hours");
        }
        if (start.isBefore(clock.now())) {
            throw ApiException.unprocessable("slot-in-past", "The interview cannot start in the past");
        }
        return new Slot(start, e);
    }

    private List<Slot> validSlots(List<Slot> slots) {
        if (slots == null) {
            return List.of();
        }
        if (slots.size() > MAX_SLOTS) {
            throw ApiException.unprocessable("too-many-slots", "At most " + MAX_SLOTS + " slots can be proposed");
        }
        List<Slot> out = new ArrayList<>();
        for (Slot s : slots) {
            out.add(slot(s == null ? null : s.start(), s == null ? null : s.end(), null));
        }
        return out.stream().filter(Objects::nonNull).toList();
    }

    /** Warnings for a manual slot: holiday (C27) and busy panelists (Recruitment's interviews + connector). */
    private List<Warning> checkSlot(SelectionContext ctx, Slot slot, List<UUID> panel, UUID ignoreInterview) {
        List<Warning> out = new ArrayList<>();
        LocalDate day = LocalDate.ofInstant(slot.start(), BusinessClock.VIETNAM);
        if (holidayDates(ctx, day, day).contains(day)) {
            out.add(new Warning("holiday", "The interview falls on a holiday of the legal entity", Map.of("date",
                    day.toString())));
        }
        Set<UUID> busy = new HashSet<>();
        db.jdbc().sql("""
                        select distinct p.user_account_id from rec.interview i
                          join rec.interview_panel p on p.tenant_id = i.tenant_id and p.interview_id = i.id
                         where i.tenant_id = :t and i.status = 'SCHEDULED' and p.user_account_id in (:users)
                           and i.scheduled_start_at < :e and i.scheduled_end_at > :s
                           and i.id is distinct from cast(:ignore as uuid)""")
                .param("t", SelectionContexts.tenant()).param("users", panel.isEmpty() ? List.of(Ids.newId()) : panel)
                .param("s", ts(slot.start())).param("e", ts(slot.end())).param("ignore", ignoreInterview)
                .query(UUID.class).list().forEach(busy::add);
        calendar.freeBusy(panel, slot.start(), slot.end()).forEach((u, list) -> {
            if (list.stream().anyMatch(b -> b.start().isBefore(slot.end()) && slot.start().isBefore(b.end()))) {
                busy.add(u);
            }
        });
        if (!busy.isEmpty()) {
            out.add(new Warning("panel-busy", "Some panelists have another interview at that time",
                    Map.of("userAccountIds", List.copyOf(busy))));
        }
        return out;
    }

    private List<CalendarConnector.Busy> ownBusy(List<UUID> panel, Instant from, Instant to, UUID ignore) {
        if (panel.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select i.scheduled_start_at, i.scheduled_end_at from rec.interview i
                          join rec.interview_panel p on p.tenant_id = i.tenant_id and p.interview_id = i.id
                         where i.tenant_id = :t and i.status = 'SCHEDULED' and p.user_account_id in (:users)
                           and i.scheduled_start_at < :to and i.scheduled_end_at > :from
                           and i.id is distinct from cast(:ignore as uuid)""")
                .param("t", SelectionContexts.tenant()).param("users", panel).param("from", ts(from))
                .param("to", ts(to)).param("ignore", ignore)
                .query((rs, n) -> new CalendarConnector.Busy(instant(rs.getTimestamp(1)), instant(rs.getTimestamp(2))))
                .list();
    }

    private Set<LocalDate> holidayDates(SelectionContext ctx, LocalDate from, LocalDate to) {
        HolidayCalendars h = holidays.getIfAvailable();
        Set<LocalDate> out = new HashSet<>();
        if (h == null) {
            return out;
        }
        try {
            h.holidays(ctx.legalEntityId(), ctx.workLocationId(), from, to, null).stream()
                    .filter(x -> !x.foreignersOnly()).forEach(x -> out.add(x.date()));
        } catch (RuntimeException e) {
            // T&A not available for the tenant: no holiday known, slots are still proposed
        }
        return out;
    }

    private Instant due(SelectionContext ctx, Instant end) {
        return end.plus(Duration.ofHours(catalogues.scorecardSlaHours(ctx.legalEntityId())));
    }

    private int nextRound(UUID applicationId) {
        return db.jdbc().sql("""
                        select coalesce(max(round_no), 0) + 1 from rec.interview
                         where tenant_id = :t and application_id = :a and status not in ('CANCELLED','RESCHEDULED')""")
                .param("t", SelectionContexts.tenant()).param("a", applicationId).query(Integer.class).single();
    }

    private void setStatus(UUID id, String status, String reason) {
        db.jdbc().sql("""
                        update rec.interview set status = :s, cancel_reason_code = coalesce(:r, cancel_reason_code),
                               updated_by = :u, version = version + 1 where tenant_id = :t and id = :id""")
                .param("s", status).param("r", reason).param("u", SelectionContexts.currentUser())
                .param("t", SelectionContexts.tenant()).param("id", id).update();
    }

    /** Calendar event (and video link), panel notification and the candidate's invitation of a slot. */
    private void onScheduled(UUID id, SelectionContext ctx, Slot slot, boolean wantVideo, String eventCode) {
        List<UUID> panel = panelUsers(id);
        CalendarConnector.CreatedEvent ev = calendar.createEvent(id, slot.start(), slot.end(), panel, wantVideo);
        db.jdbc().sql("""
                        update rec.interview set calendar_event_refs = cast(:refs as jsonb),
                               meeting_url = coalesce(meeting_url, :url) where tenant_id = :t and id = :id""")
                .param("refs", json.writeValueAsString(ev.eventRefs())).param("url", ev.meetingUrl())
                .param("t", SelectionContexts.tenant()).param("id", id).update();
        int round = row(id).roundNo();
        notifyPanel(id, ctx, round, slot.start(), eventCode);
        candidates.send(ctx.candidateId(), eventCode, Map.of("interviewId", id, "startsAt", slot.start()));
    }

    void notifyPanel(UUID interviewId, SelectionContext ctx, int round, Instant start, String eventCode) {
        List<UUID> panel = panelUsers(interviewId);
        if (panel.isEmpty()) {
            return;
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("opening", ctx.openingTitle());
        payload.put("round", round);
        if (start != null) {
            payload.put("startsAt", local(start));
        }
        notifications.send(new SendRequest(eventCode, "rec", new Recipients(Set.copyOf(panel), List.of()), payload,
                "rec.interview", interviewId, "/recruitment/selection/interviews/" + interviewId,
                eventCode + ":" + interviewId + ":" + (start == null ? "" : start), null));
    }

    static String local(Instant i) {
        return LOCAL.format(i.atZone(BusinessClock.VIETNAM));
    }

    private List<Slot> slots(String text) {
        return text == null ? List.of() : json.readValue(text, new TypeReference<List<Slot>>() {
        });
    }

    private static List<UUID> ids(List<DirectoryUser> users) {
        return users.stream().map(DirectoryUser::userAccountId).toList();
    }

    static String upper(String s) {
        return s == null ? "" : s.strip().toUpperCase(java.util.Locale.ROOT);
    }

    static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static java.sql.Timestamp ts(Instant i) {
        return i == null ? null : java.sql.Timestamp.from(i);
    }

    static Instant instant(java.sql.Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
