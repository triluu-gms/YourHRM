package vn.yourhrm.attendance.internal.web.punch;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.punch.PunchLayoutService;
import vn.yourhrm.attendance.internal.application.punch.PunchLayoutService.Conversion;
import vn.yourhrm.attendance.internal.application.punch.PunchLayoutService.LayoutInput;
import vn.yourhrm.attendance.internal.application.punch.PunchLayoutService.LayoutView;
import vn.yourhrm.attendance.internal.application.punch.PunchLayoutService.Preview;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * P2C Dev3 (US-ATT-017): tenant-defined punch file layouts and the conversion of a file of such a layout into the
 * standard template {@code ATT_PUNCH_EXCEL}, which the client then uploads to Core's import engine.
 */
@RestController
@Entitled("module.att")
@RequestMapping("/api/v1/attendance/punch-layouts")
class PunchLayoutController {

    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final PunchLayoutService layouts;

    PunchLayoutController(PunchLayoutService layouts) {
        this.layouts = layouts;
    }

    record LayoutRequest(String code, String nameVi, String nameEn, Integer headerRow, Map<String, String> columns,
            String datePattern, String timePattern, String dateTimePattern, List<String> directionIn,
            List<String> directionOut, String defaultTerminal, String status, Integer version) {

        LayoutInput input() {
            return new LayoutInput(code, nameVi, nameEn, headerRow, columns, datePattern, timePattern,
                    dateTimePattern, directionIn, directionOut, defaultTerminal, status);
        }
    }


    @GetMapping
    @RequiresPermission(AttendancePermissions.PUNCH_IMPORT)
    public List<LayoutView> list() {
        return layouts.list();
    }

    @GetMapping("/{id}")
    @RequiresPermission(AttendancePermissions.PUNCH_IMPORT)
    public LayoutView get(@PathVariable UUID id) {
        return layouts.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(AttendancePermissions.DEVICE_UPDATE)
    public LayoutView create(@RequestBody LayoutRequest r) {
        return layouts.create(r.input());
    }

    @PutMapping("/{id}")
    @RequiresPermission(AttendancePermissions.DEVICE_UPDATE)
    public LayoutView update(@PathVariable UUID id, @RequestBody LayoutRequest r) {
        if (r.version() == null) {
            throw vn.yourhrm.shared.common.error.ApiException.unprocessable("version-required", "version");
        }
        return layouts.update(id, r.version(), r.input());
    }

    @PostMapping(path = "/{id}/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(AttendancePermissions.PUNCH_IMPORT)
    public Preview preview(@PathVariable UUID id, @RequestParam("file") MultipartFile file) throws IOException {
        return layouts.preview(id, file.getOriginalFilename(), file.getBytes());
    }

    /** The standard template workbook; the preview counts are in the {@code X-Converted-Rows / X-Row-Errors} headers. */
    @PostMapping(path = "/{id}/convert", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(AttendancePermissions.PUNCH_IMPORT)
    public ResponseEntity<byte[]> convert(@PathVariable UUID id, @RequestParam("file") MultipartFile file)
            throws IOException {
        Conversion c = layouts.convert(id, file.getOriginalFilename(), file.getBytes());
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(XLSX))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + c.fileName() + "\"")
                .header("X-Converted-Rows", String.valueOf(c.preview().convertedRows()))
                .header("X-Row-Errors", String.valueOf(c.preview().errors().size()))
                .header(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, "X-Converted-Rows, X-Row-Errors, Content-Disposition")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(c.workbook());
    }
}
