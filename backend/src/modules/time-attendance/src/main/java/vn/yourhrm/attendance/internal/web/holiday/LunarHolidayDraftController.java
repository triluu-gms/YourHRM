package vn.yourhrm.attendance.internal.web.holiday;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.holiday.LunarHolidayDraftService;
import vn.yourhrm.attendance.internal.application.holiday.LunarHolidayDraftService.ApplyResult;
import vn.yourhrm.attendance.internal.application.holiday.LunarHolidayDraftService.DraftView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Lunar-based VN holidays generated into a tenant calendar as a draft for review (BR-ATT-002): generate, list, read,
 * apply, discard. See {@link LunarHolidayDraftService}.
 */
@RestController
@Entitled("module.att")
@RequestMapping("/api/v1/attendance/holiday-calendars/{calendarId}/lunar-drafts")
class LunarHolidayDraftController {

    private final LunarHolidayDraftService drafts;

    LunarHolidayDraftController(LunarHolidayDraftService drafts) {
        this.drafts = drafts;
    }

    /** {@code fullPack} (P2C Dev3, BR-ATT-002): the 11 days of the VN pack, not only the lunar ones. */
    record GenerateRequest(@NotNull Integer year, Integer tetDaysBefore, Boolean fullPack) {
    }

    record RangeRequest(@NotNull Integer fromYear, @NotNull Integer toYear, Integer tetDaysBefore, Boolean fullPack) {
    }

    record DecisionRequest(@NotNull Integer version, String note) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(AttendancePermissions.HOLIDAY_CALENDAR_UPDATE)
    public DraftView generate(@PathVariable UUID calendarId, @Valid @RequestBody GenerateRequest req) {
        return drafts.generate(calendarId, req.year(), req.tetDaysBefore(), Boolean.TRUE.equals(req.fullPack()));
    }

    /** P2C Dev3: one draft per year of the range (e.g. 2026-2030); years with an open draft are skipped. */
    @PostMapping("/range")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(AttendancePermissions.HOLIDAY_CALENDAR_UPDATE)
    public LunarHolidayDraftService.RangeResult generateRange(@PathVariable UUID calendarId,
            @Valid @RequestBody RangeRequest req) {
        return drafts.generateRange(calendarId, req.fromYear(), req.toYear(), req.tetDaysBefore(),
                Boolean.TRUE.equals(req.fullPack()));
    }

    @GetMapping
    @RequiresPermission(AttendancePermissions.HOLIDAY_CALENDAR_VIEW)
    public List<DraftView> list(@PathVariable UUID calendarId) {
        return drafts.list(calendarId);
    }

    @GetMapping("/{draftId}")
    @RequiresPermission(AttendancePermissions.HOLIDAY_CALENDAR_VIEW)
    public DraftView get(@PathVariable UUID calendarId, @PathVariable UUID draftId) {
        return drafts.get(calendarId, draftId);
    }

    @PostMapping("/{draftId}/apply")
    @RequiresPermission(AttendancePermissions.HOLIDAY_CALENDAR_UPDATE)
    public ApplyResult apply(@PathVariable UUID calendarId, @PathVariable UUID draftId,
            @Valid @RequestBody DecisionRequest req) {
        return drafts.apply(calendarId, draftId, req.version(), req.note());
    }

    @PostMapping("/{draftId}/discard")
    @RequiresPermission(AttendancePermissions.HOLIDAY_CALENDAR_UPDATE)
    public DraftView discard(@PathVariable UUID calendarId, @PathVariable UUID draftId,
            @Valid @RequestBody DecisionRequest req) {
        return drafts.discard(calendarId, draftId, req.version(), req.note());
    }
}
