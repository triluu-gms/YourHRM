package vn.yourhrm.recruitment.internal.pipeline;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.pipeline.CandidateMessageService.MessageView;
import vn.yourhrm.recruitment.internal.pipeline.CandidateMessageService.Template;
import vn.yourhrm.recruitment.internal.pipeline.CandidateMessageService.TimelineEntry;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/** Candidate message templates, sending (one / bulk) and the candidate timeline (BR-REC-030/031). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class CandidateMessageController {

    private final CandidateMessageService messages;

    CandidateMessageController(CandidateMessageService messages) {
        this.messages = messages;
    }

    record TemplateRequest(@NotBlank String code, @NotBlank String purpose, String channel,
            @Size(max = 300) String subjectVi, @NotBlank @Size(max = 10000) String bodyVi,
            @Size(max = 300) String subjectEn, @Size(max = 10000) String bodyEn, Boolean active, Integer version) {
    }

    record SendRequest(@NotBlank String templateCode, UUID applicationId, String locale) {
    }

    record BulkSendRequest(@NotBlank String templateCode, @NotEmpty @Size(max = 200) List<UUID> applicationIds,
            String locale) {
    }

    record BulkItem(UUID applicationId, boolean ok, String status, String errorCode) {
    }

    @GetMapping("/message-templates")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MESSAGE_SEND)
    public List<Template> templates() {
        return messages.templates();
    }

    @PutMapping("/message-templates")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_CONFIG_MANAGE)
    public Template save(@Valid @RequestBody TemplateRequest r) {
        return messages.save(r.code(), r.purpose(), r.channel(), r.subjectVi(), r.bodyVi(), r.subjectEn(),
                r.bodyEn(), r.active(), r.version());
    }

    @PostMapping("/candidates/{id}/messages")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MESSAGE_SEND)
    public ResponseEntity<MessageView> send(@PathVariable UUID id, @Valid @RequestBody SendRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(messages.send(id, r.applicationId(), r.templateCode(), r.locale(), false));
    }

    @GetMapping("/candidates/{id}/messages")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_VIEW)
    public List<MessageView> list(@PathVariable UUID id) {
        return messages.messages(id);
    }

    @GetMapping("/candidates/{id}/timeline")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_VIEW)
    public List<TimelineEntry> timeline(@PathVariable UUID id) {
        return messages.timeline(id);
    }

    /** Bulk e-mail to the candidates of applications (BR-REC-029); every message is sent and logged on its own. */
    @PostMapping("/applications/bulk-message")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_MESSAGE_SEND)
    public List<BulkItem> bulk(@Valid @RequestBody BulkSendRequest r) {
        List<BulkItem> out = new ArrayList<>();
        for (UUID app : r.applicationIds().stream().distinct().toList()) {
            try {
                MessageView m = messages.send(messages.candidateOf(app), app, r.templateCode(), r.locale(), true);
                out.add(new BulkItem(app, true, m.status(), null));
            } catch (ApiException e) {
                out.add(new BulkItem(app, false, null, e.code()));
            }
        }
        return out;
    }
}
