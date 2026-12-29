package vn.yourhrm.attendance.internal.web.capture;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import vn.yourhrm.attendance.internal.application.capture.AgentApiService;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService.HeartbeatAck;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService.JsonPunch;
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService.Receipt;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * P2C Dev3 (BR-ATT-021, NFR-ATT-004 / 010): the API of the on-premise connector agent, authenticated by a device
 * credential in the {@value #HEADER} header (no user JWT; {@link AttendanceAgentSecurity} admits the path and
 * {@link AgentApiService} verifies the credential and binds its tenant). Same bodies and receipts as the
 * user-authenticated agent endpoints {@code /connector/devices/{code}/*}; the device is the credential's.
 */
@Baseline("connector agent: no tenant user; the device credential binds the tenant and the service checks module.att")
@RestController
@RequestMapping(AgentApiController.BASE)
class AgentApiController {

    static final String BASE = "/api/v1/attendance/agent/v1";
    static final String HEADER = "X-Device-Credential";
    private static final String REASON = "connector agent: the device credential in the X-Device-Credential header "
            + "authenticates the call (AgentApiService)";

    private final AgentApiService agent;

    AgentApiController(AgentApiService agent) {
        this.agent = agent;
    }

    record HeartbeatRequest(LocalDateTime deviceTime, @Size(max = 40) String agentVersion, Integer bufferedCount,
            Instant oldestBufferedAt) {
    }

    record BatchRequest(@NotBlank @Size(max = 128) String batchId, LocalDateTime deviceTime,
            @NotNull @Size(max = 5000) List<@Valid JsonPunch> punches) {
    }

    @PostMapping("/heartbeat")
    @PublicEndpoint(reason = REASON)
    public HeartbeatAck heartbeat(@RequestHeader(name = HEADER, required = false) String credential,
            @Valid @RequestBody HeartbeatRequest r) {
        return agent.heartbeat(credential, r.deviceTime(), r.agentVersion(), r.bufferedCount(), r.oldestBufferedAt());
    }

    @PostMapping(path = "/batches", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PublicEndpoint(reason = REASON)
    public Receipt batch(@RequestHeader(name = HEADER, required = false) String credential,
            @Valid @RequestBody BatchRequest r) {
        return agent.batch(credential, r.batchId(), r.deviceTime(), r.punches());
    }

    @PostMapping(path = "/payload", consumes = {MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_OCTET_STREAM_VALUE,
            MediaType.APPLICATION_JSON_VALUE})
    @PublicEndpoint(reason = REASON)
    public Receipt payload(@RequestHeader(name = HEADER, required = false) String credential,
            @RequestParam(required = false) String batchId,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) LocalDateTime deviceTime,
            @RequestBody byte[] body) {
        return agent.payload(credential, batchId, deviceTime, body);
    }

    @PostMapping(path = "/payload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PublicEndpoint(reason = REASON)
    public Receipt multipartPayload(@RequestHeader(name = HEADER, required = false) String credential,
            @RequestParam(required = false) String batchId,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) LocalDateTime deviceTime,
            MultipartHttpServletRequest request) throws IOException {
        return agent.payload(credential, batchId, deviceTime, MultipartEvents.jsonArray(request));
    }
}
