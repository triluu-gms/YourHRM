package vn.yourhrm.attendance.internal.application.holiday;

import static vn.yourhrm.attendance.internal.application.holiday.HolidayDateRules.invalid;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.HolidayCalendarChanged.Change;
import vn.yourhrm.attendance.internal.domain.holiday.LunarCalendar;
import vn.yourhrm.attendance.internal.domain.holiday.VnHolidayPack;
import vn.yourhrm.attendance.internal.domain.holiday.VnLunarHolidays;
import vn.yourhrm.attendance.internal.domain.holiday.VnLunarHolidays.Line;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.holiday.HolidayCalendarStore;
import vn.yourhrm.attendance.internal.infra.holiday.HolidayCalendarStore.CalendarRow;
import vn.yourhrm.attendance.internal.infra.holiday.HolidayCalendarStore.DateEntry;
import vn.yourhrm.attendance.internal.infra.holiday.HolidayDraftStore;
import vn.yourhrm.attendance.internal.infra.holiday.HolidayDraftStore.DraftRow;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Lunar-based VN holidays of a year generated into a tenant calendar as a <b>draft for review</b> (BR-ATT-002; review
 * 2026-12-07 §3.3 ATT-002). The administrator generates the draft (Tết Âm lịch, 5 days, and Giỗ Tổ Hùng Vương
 * 10/3 âm lịch, converted with {@link LunarCalendar} in UTC+7), checks it against the government's notice for the
 * year, and then applies it (the dates become PUBLIC holidays of the calendar, {@code att.HolidayCalendarChanged}) or
 * discards it. Nothing reaches daily processing before the apply. The tool never writes the platform template
 * (invariant 11) and never presents its output as released legal data (X5 / Q7 need legal sign-off).
 *
 * <p>Authorisation: {@code att.holiday_calendar.update} with scope on every legal entity using the calendar, like any
 * other change of the calendar. Generate, apply and discard are audited; the draft table is row-audited.
 */
@Service
public class LunarHolidayDraftService {

    static final String NOTICE_VI = "Dự thảo tính theo âm lịch Việt Nam (UTC+7), không phải dữ liệu pháp lý đã phát"
            + " hành. Đối chiếu thông báo nghỉ Tết của Chính phủ cho năm này trước khi áp dụng [verify-legal].";
    static final String NOTICE_EN = "Draft computed from the Vietnamese lunar calendar (UTC+7), not released legal"
            + " data. Check it against the government's holiday notice for the year before applying [verify-legal].";

    /**
     * @param existing the calendar already has an active PUBLIC holiday for everyone on that date (skipped on apply)
     */
    public record DraftLineView(LocalDate holidayDate, String holidayCode, String nameVi, String nameEn,
            Integer lunarMonth, Integer lunarDay, boolean lunarLeapMonth, String legalRef, boolean existing) {
    }

    public record DraftView(UUID id, UUID calendarId, int year, String generator, int tzOffsetHours,
            int tetDaysBefore, String status, List<DraftLineView> lines, String noticeVi, String noticeEn,
            Instant decidedAt, UUID decidedBy, String decisionNote, Instant createdAt, UUID createdBy, int version) {
    }

    public record ApplyResult(DraftView draft, List<LocalDate> added, List<LocalDate> skipped) {
    }

    private final HolidayCalendarService calendars;
    private final HolidayCalendarStore store;
    private final HolidayDraftStore drafts;
    private final HolidayChangeEvents events;
    private final AuditLog audit;

    public LunarHolidayDraftService(HolidayCalendarService calendars, HolidayCalendarStore store,
            HolidayDraftStore drafts, HolidayChangeEvents events, AuditLog audit) {
        this.calendars = calendars;
        this.store = store;
        this.drafts = drafts;
        this.events = events;
        this.audit = audit;
    }

    /** Generates the draft of {@code year}; {@code tetDaysBefore} (default 1) Tết days lie before 1/1 âm lịch. */
    @AttTransactional
    public DraftView generate(UUID calendarId, int year, Integer tetDaysBefore) {
        return generate(calendarId, year, tetDaysBefore, false);
    }

    /**
     * P2C Dev3 (BR-ATT-002): {@code fullPack} = the 11 days of the VN pack of the year (Tết Dương lịch, 5 days of Tết
     * Âm lịch, Giỗ Tổ, 30/4, 1/5, 2/9 and its adjacent day, {@link VnHolidayPack}), else only the lunar days. A draft
     * either way: nothing reaches daily processing before an administrator applies it.
     */
    @AttTransactional
    public DraftView generate(UUID calendarId, int year, Integer tetDaysBefore, boolean fullPack) {
        CalendarRow c = calendars.loadForUpdate(calendarId);
        if (year < 2000 || year > 2100) {
            throw invalid("invalid-year", "The year must be between 2000 and 2100");
        }
        int before = tetDaysBefore == null ? VnLunarHolidays.DEFAULT_TET_DAYS_BEFORE : tetDaysBefore;
        if (before < 0 || before >= VnLunarHolidays.TET_DAYS) {
            throw invalid("invalid-tet-days-before", "Tết days before the lunar new year are 0.."
                    + (VnLunarHolidays.TET_DAYS - 1));
        }
        List<Line> lines = fullPack ? VnHolidayPack.draftLines(year, before) : VnLunarHolidays.generate(year, before);
        UUID id = drafts.insert(c.id(), year, fullPack ? HolidayDraftStore.GENERATOR_PACK
                : HolidayDraftStore.GENERATOR_LUNAR, LunarCalendar.VN_UTC_OFFSET, before, lines);
        audit.record(new BusinessAction("GENERATE", "att", "holiday_draft", id, null, Map.of("calendar", c.code(),
                "year", String.valueOf(year), "tetDaysBefore", String.valueOf(before), "fullPack",
                String.valueOf(fullPack), "dates",
                lines.stream().map(l -> l.holidayDate().toString()).collect(Collectors.joining(",")))));
        return view(load(calendarId, id));
    }

    /** P2C Dev3: drafts of the years {@code from..to} (at most 10); a year with an open draft is skipped. */
    public record RangeResult(List<DraftView> drafts, List<Integer> skippedYears) {
    }

    static final int MAX_RANGE_YEARS = 10;

    @AttTransactional
    public RangeResult generateRange(UUID calendarId, int from, int to, Integer tetDaysBefore, boolean fullPack) {
        if (to < from || to - from + 1 > MAX_RANGE_YEARS) {
            throw invalid("invalid-year-range", "The range is 1-" + MAX_RANGE_YEARS + " years, from <= to");
        }
        calendars.loadForUpdate(calendarId);
        Set<Integer> open = drafts.drafts(calendarId).stream().filter(d -> "DRAFT".equals(d.status()))
                .map(DraftRow::year).collect(Collectors.toSet());
        List<DraftView> out = new ArrayList<>();
        List<Integer> skipped = new ArrayList<>();
        for (int y = from; y <= to; y++) {
            if (open.contains(y)) {
                skipped.add(y);
            } else {
                out.add(generate(calendarId, y, tetDaysBefore, fullPack));
            }
        }
        return new RangeResult(out, skipped);
    }

    @AttTransactional(readOnly = true)
    public List<DraftView> list(UUID calendarId) {
        calendars.get(calendarId);
        return drafts.drafts(calendarId).stream().map(this::view).toList();
    }

    @AttTransactional(readOnly = true)
    public DraftView get(UUID calendarId, UUID draftId) {
        calendars.get(calendarId);
        return view(load(calendarId, draftId));
    }

    /**
     * Adds the draft's dates as PUBLIC holidays (paid, for everyone) with their lunar reference; dates the calendar
     * already holds as such are skipped. The draft becomes APPLIED.
     */
    @AttTransactional
    public ApplyResult apply(UUID calendarId, UUID draftId, int version, String note) {
        CalendarRow c = calendars.loadForUpdate(calendarId);
        DraftRow d = open(calendarId, draftId);
        Set<String> existing = existingKeys(c.id(), d.year());
        List<LocalDate> added = new ArrayList<>();
        List<LocalDate> skipped = new ArrayList<>();
        for (Line l : d.lines()) {
            DateEntry e = HolidayDateRules.validated(entry(l));
            if (existing.contains(e.key())) {
                skipped.add(l.holidayDate());
                continue;
            }
            store.insertDate(c.id(), e);
            added.add(l.holidayDate());
        }
        String why = blankToNull(note);
        if (!drafts.decide(d.id(), "APPLIED", why, version)) {
            throw stale();
        }
        Map<String, String> details = new LinkedHashMap<>();
        details.put("calendar", c.code());
        details.put("year", String.valueOf(d.year()));
        details.put("added", added.stream().map(LocalDate::toString).collect(Collectors.joining(",")));
        details.put("skipped", skipped.stream().map(LocalDate::toString).collect(Collectors.joining(",")));
        if (why != null) {
            details.put("note", why);
        }
        audit.record(new BusinessAction("APPLY_LUNAR_DRAFT", "att", "holiday_draft", d.id(), null, details));
        events.datesChanged(c, Change.DATE_ADDED, added);
        return new ApplyResult(view(load(calendarId, draftId)), added, skipped);
    }

    @AttTransactional
    public DraftView discard(UUID calendarId, UUID draftId, int version, String note) {
        CalendarRow c = calendars.loadForUpdate(calendarId);
        DraftRow d = open(calendarId, draftId);
        String why = blankToNull(note);
        if (!drafts.decide(d.id(), "DISCARDED", why, version)) {
            throw stale();
        }
        Map<String, String> details = new LinkedHashMap<>();
        details.put("calendar", c.code());
        details.put("year", String.valueOf(d.year()));
        if (why != null) {
            details.put("note", why);
        }
        audit.record(new BusinessAction("DISCARD", "att", "holiday_draft", d.id(), null, details));
        return view(load(calendarId, draftId));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private DraftRow load(UUID calendarId, UUID draftId) {
        return drafts.draft(calendarId, draftId).orElseThrow(() -> ApiException.notFound("Holiday draft", draftId));
    }

    private DraftRow open(UUID calendarId, UUID draftId) {
        DraftRow d = load(calendarId, draftId);
        if (!"DRAFT".equals(d.status())) {
            throw ApiException.conflict("holiday-draft-decided", "The draft is already " + d.status());
        }
        return d;
    }

    private Set<String> existingKeys(UUID calendarId, int year) {
        return store.dates(calendarId, false, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), false).stream()
                .map(r -> r.entry().key()).collect(Collectors.toSet());
    }

    private static DateEntry entry(Line l) {
        return new DateEntry(l.holidayDate(), "PUBLIC", l.holidayCode(), l.nameVi(), l.nameEn(), l.lunarMonth(),
                l.lunarDay(), l.lunarLeapMonth(), null, true, "ALL", null, l.legalRef());
    }

    private DraftView view(DraftRow d) {
        Set<String> existing = "DRAFT".equals(d.status()) ? existingKeys(d.calendarId(), d.year()) : Set.of();
        List<DraftLineView> lines = d.lines().stream().map(l -> new DraftLineView(l.holidayDate(), l.holidayCode(),
                l.nameVi(), l.nameEn(), l.lunarMonth(), l.lunarDay(), l.lunarLeapMonth(), l.legalRef(),
                existing.contains(entry(l).key()))).toList();
        return new DraftView(d.id(), d.calendarId(), d.year(), d.generator(), d.tzOffsetHours(), d.tetDaysBefore(),
                d.status(), lines, NOTICE_VI, NOTICE_EN, d.decidedAt(), d.decidedBy(), d.decisionNote(),
                d.createdAt(), d.createdBy(), d.version());
    }

    private static String blankToNull(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        if (s.strip().length() > 1000) {
            throw invalid("note-too-long", "The note is at most 1000 characters");
        }
        return s.strip();
    }

    private static ApiException stale() {
        return ApiException.conflict("stale-version", "The draft was changed by someone else; reload it");
    }
}
