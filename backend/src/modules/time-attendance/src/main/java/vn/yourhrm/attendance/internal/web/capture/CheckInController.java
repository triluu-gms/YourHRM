package vn.yourhrm.attendance.internal.web.capture;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.capture.CheckInService;
import vn.yourhrm.attendance.internal.application.capture.CheckInService.CheckInOptions;
import vn.yourhrm.attendance.internal.application.capture.CheckInService.CheckInRequest;
import vn.yourhrm.attendance.internal.application.capture.CheckInService.CheckInResult;
import vn.yourhrm.attendance.internal.application.capture.CheckInService.CheckInView;
import vn.yourhrm.attendance.internal.application.capture.CheckInService.SelfieContent;
import vn.yourhrm.attendance.internal.application.capture.CheckInService.SensitiveView;
import vn.yourhrm.attendance.internal.application.capture.GeofenceService;
import vn.yourhrm.attendance.internal.application.capture.GeofenceService.GeofenceInput;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.GeofenceRow;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Mobile / ESS web check-in (BR-ATT-023 / 024, NFR-ATT-009 / 011), the review of held check-ins, the audited read of
 * their sensitive values (NFR-ATT-008) and the check-in zones. The client address of a web check-in is the request's
 * remote address (the reverse proxy must forward the real address: {@code server.forward-headers-strategy}).
 */
@RestController
@Entitled("module.att")
@RequestMapping("/api/v1/attendance")
class CheckInController {

    private final CheckInService checkIns;
    private final GeofenceService geofences;

    CheckInController(CheckInService checkIns, GeofenceService geofences) {
        this.checkIns = checkIns;
        this.geofences = geofences;
    }

    record DecisionRequest(@NotNull Boolean approve, @Size(max = 1000) String note) {
    }

    record GeofenceRequest(Integer version, @NotBlank String code, @NotBlank String name, @NotNull UUID legalEntityId,
            UUID locationId, BigDecimal latitude, BigDecimal longitude, Integer radiusM, String status,
            List<GeofenceService.WifiInput> wifi) {

        GeofenceInput input() {
            return new GeofenceInput(code, name, legalEntityId, locationId, latitude, longitude, radiusM, status, wifi);
        }
    }

    // ------------------------------------------------------------------------------------------------- employee

    @GetMapping("/me/check-in")
    @RequiresPermission(AttendancePermissions.PUNCH_CHECKIN)
    public CheckInOptions options(@RequestParam(required = false) UUID employmentId) {
        return checkIns.options(employmentId);
    }

    @GetMapping("/me/check-ins")
    @RequiresPermission(AttendancePermissions.PUNCH_CHECKIN)
    public List<CheckInView> mine(@RequestParam(required = false) UUID employmentId,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return checkIns.myCheckIns(employmentId, from, to);
    }

    /** Mobile app check-in: GPS / Wi-Fi / selfie / integrity signals (BR-ATT-023, NFR-ATT-009). */
    @PostMapping("/me/check-ins/mobile")
    @RequiresPermission(AttendancePermissions.PUNCH_CHECKIN)
    public CheckInResult mobile(@Valid @RequestBody CheckInRequest r, HttpServletRequest http) {
        return checkIns.checkIn(CheckInRules.MOBILE, r, http.getRemoteAddr());
    }

    /** ESS web check-in (BR-ATT-024): no location, the IP range of the legal entity / location applies. */
    @PostMapping("/me/check-ins/web")
    @RequiresPermission(AttendancePermissions.PUNCH_CHECKIN)
    public CheckInResult web(@Valid @RequestBody CheckInRequest r, HttpServletRequest http) {
        return checkIns.checkIn(CheckInRules.WEB, new CheckInRequest(r.employmentId(), r.clientRef(), r.direction(),
                null, null, null, null, null, null, null, null, null), http.getRemoteAddr());
    }

    // ------------------------------------------------------------------------------------------------- reviewer

    @GetMapping("/check-ins")
    @RequiresPermission(AttendancePermissions.PUNCH_REVIEW)
    public List<CheckInView> list(@RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to,
            @RequestParam(required = false) String reviewStatus, @RequestParam(required = false) String outcome,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") int offset) {
        return checkIns.list(from, to, reviewStatus, outcome, limit, offset);
    }

    @GetMapping("/check-ins/{id}")
    @RequiresPermission(AttendancePermissions.PUNCH_REVIEW)
    public CheckInView get(@PathVariable UUID id) {
        return checkIns.get(id);
    }

    @PostMapping("/check-ins/{id}/decision")
    @RequiresPermission(AttendancePermissions.PUNCH_REVIEW)
    public CheckInView decide(@PathVariable UUID id, @Valid @RequestBody DecisionRequest r) {
        return checkIns.decide(id, r.approve(), r.note());
    }

    @GetMapping("/check-ins/{id}/sensitive")
    @RequiresPermission(AttendancePermissions.CAPTURE_SENSITIVE_VIEW)
    public ResponseEntity<SensitiveView> sensitive(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(checkIns.sensitive(id));
    }

    @GetMapping("/check-ins/{id}/selfie")
    @RequiresPermission(AttendancePermissions.CAPTURE_SENSITIVE_VIEW)
    public ResponseEntity<byte[]> selfie(@PathVariable UUID id) {
        SelfieContent s = checkIns.selfie(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType(s.contentType())).body(s.data());
    }

    // ------------------------------------------------------------------------------------------------- zones

    @GetMapping("/geofences")
    @RequiresPermission(AttendancePermissions.GEOFENCE_VIEW)
    public List<GeofenceRow> geofences(@RequestParam(required = false) UUID legalEntityId) {
        return geofences.list(legalEntityId);
    }

    @GetMapping("/geofences/{id}")
    @RequiresPermission(AttendancePermissions.GEOFENCE_VIEW)
    public GeofenceRow geofence(@PathVariable UUID id) {
        return geofences.get(id);
    }

    @PostMapping("/geofences")
    @RequiresPermission(AttendancePermissions.GEOFENCE_UPDATE)
    public GeofenceRow create(@Valid @RequestBody GeofenceRequest r) {
        return geofences.create(r.input());
    }

    @PutMapping("/geofences/{id}")
    @RequiresPermission(AttendancePermissions.GEOFENCE_UPDATE)
    public GeofenceRow update(@PathVariable UUID id, @Valid @RequestBody GeofenceRequest r) {
        if (r.version() == null) {
            throw vn.yourhrm.shared.common.error.ApiException.unprocessable("version-required", "version");
        }
        return geofences.update(id, r.version(), r.input());
    }
}
