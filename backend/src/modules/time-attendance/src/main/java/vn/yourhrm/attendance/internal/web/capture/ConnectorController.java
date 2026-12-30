package vn.yourhrm.attendance.internal.web.capture;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService.ConnectorInput;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService.ConnectorView;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService.HeartbeatAck;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService.JsonPunch;
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService.Receipt;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Online device connectors (BR-ATT-021, BR-ATT-026, NFR-ATT-001 / 004): administration of a device's connector and the
 * agent endpoints under {@code /connector/devices/{code}}. A batch answers with its receipt (also when it is a replay:
 * {@code replay = true}); the agent removes the punches from its offline buffer only after a receipt.
 */
@RestController
@Entitled("module.att")
@RequestMapping("/api/v1/attendance")
class ConnectorController {

    private final ConnectorService connectors;

    ConnectorController(ConnectorService connectors) {
        this.connectors = connectors;
    }

    record ConnectorRequest(@NotNull Integer version, @NotBlank String connectorType, String adapterCode,
            Boolean applyClockCorrection) {
    }

    record HeartbeatRequest(LocalDateTime deviceTime, @Size(max = 40) String agentVersion, Integer bufferedCount,
            Instant oldestBufferedAt) {
    }

    record BatchRequest(@NotBlank @Size(max = 128) String batchId, LocalDateTime deviceTime,
            @NotNull @Size(max = 5000) List<@Valid JsonPunch> punches) {
    }

    // ------------------------------------------------------------------------------------------ administration

    @GetMapping("/connectors")
    @RequiresPermission(AttendancePermissions.DEVICE_VIEW)
    public List<ConnectorView> list() {
        return connectors.list();
    }

    @GetMapping("/devices/{id}/connector")
    @RequiresPermission(AttendancePermissions.DEVICE_VIEW)
    public ConnectorView get(@PathVariable UUID id) {
        return connectors.view(id);
    }

    @PutMapping("/devices/{id}/connector")
    @RequiresPermission(AttendancePermissions.DEVICE_UPDATE)
    public ConnectorView configure(@PathVariable UUID id, @Valid @RequestBody ConnectorRequest r) {
        return connectors.configure(id, r.version(), new ConnectorInput(r.connectorType(), r.adapterCode(),
                r.applyClockCorrection()));
    }

    // -------------------------------------------------------------------------------------------------- agent

    @PostMapping("/connector/devices/{code}/heartbeat")
    @RequiresPermission(AttendancePermissions.DEVICE_INGEST)
    public HeartbeatAck heartbeat(@PathVariable String code, @Valid @RequestBody HeartbeatRequest r) {
        return connectors.heartbeat(code, r.deviceTime(), r.agentVersion(), r.bufferedCount(), r.oldestBufferedAt());
    }

    @PostMapping(path = "/connector/devices/{code}/batches", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RequiresPermission(AttendancePermissions.DEVICE_INGEST)
    public Receipt batch(@PathVariable String code, @Valid @RequestBody BatchRequest r) {
        return connectors.pushJson(code, r.batchId(), r.deviceTime(), r.punches());
    }

    /**
     * Vendor payload as the terminal / agent sends it: ZKTeco ADMS ATTLOG lines (text) or, P2C Dev3, Hikvision ISAPI
     * events (JSON document or JSON lines).
     */
    @PostMapping(path = "/connector/devices/{code}/payload",
            consumes = {MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_OCTET_STREAM_VALUE,
                    MediaType.APPLICATION_JSON_VALUE})
    @RequiresPermission(AttendancePermissions.DEVICE_INGEST)
    public Receipt payload(@PathVariable String code, @RequestParam(required = false) String batchId,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) LocalDateTime deviceTime,
            @RequestBody byte[] body) {
        return connectors.pushPayload(code, batchId, deviceTime, body);
    }

    // P2C Dev3 (BR-ATT-021): Hikvision terminals in "HTTP listening" mode post multipart/form-data: one JSON part per
    // event (field or file part) and optional pictures. Pictures are never read nor stored (NFR-ATT-008).
    @PostMapping(path = "/connector/devices/{code}/payload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(AttendancePermissions.DEVICE_INGEST)
    public Receipt multipartPayload(@PathVariable String code, @RequestParam(required = false) String batchId,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) LocalDateTime deviceTime,
            org.springframework.web.multipart.MultipartHttpServletRequest request) throws java.io.IOException {
        return connectors.pushPayload(code, batchId, deviceTime, MultipartEvents.jsonArray(request));
    }
}
