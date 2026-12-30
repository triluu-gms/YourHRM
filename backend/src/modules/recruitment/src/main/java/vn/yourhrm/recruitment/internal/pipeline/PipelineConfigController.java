package vn.yourhrm.recruitment.internal.pipeline;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.pipeline.PipelineTemplateService.StageInput;
import vn.yourhrm.recruitment.internal.pipeline.PipelineTemplateService.StageView;
import vn.yourhrm.recruitment.internal.pipeline.PipelineTemplateService.TemplateView;
import vn.yourhrm.recruitment.internal.pipeline.ReasonCodes.ReasonCode;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Pipeline templates and stages (BR-REC-027), stages per opening, reason codes (BR-REC-029). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class PipelineConfigController {

    private final PipelineTemplateService templates;
    private final ReasonCodes reasons;

    PipelineConfigController(PipelineTemplateService templates, ReasonCodes reasons) {
        this.templates = templates;
        this.reasons = reasons;
    }

    record StageRequest(@NotBlank @Size(max = 40) String code, @NotBlank @Size(max = 200) String nameVi,
            @Size(max = 200) String nameEn, @NotBlank String stageType, Integer seq) {

        StageInput input() {
            return new StageInput(code, nameVi, nameEn, stageType, seq);
        }
    }

    record CreateTemplateRequest(@NotBlank @Size(max = 40) String code, @NotBlank @Size(max = 200) String name,
            Boolean isDefault, @NotEmpty List<@Valid StageRequest> stages) {
    }

    record UpdateTemplateRequest(@Size(max = 200) String name, Boolean isDefault, String status,
            @NotNull Integer version) {
    }

    record UpdateStageRequest(@Size(max = 200) String nameVi, @Size(max = 200) String nameEn, Integer seq,
            Boolean active, @NotNull Integer version) {
    }

    record ReasonRequest(@NotBlank String kind, @NotBlank String code, @Size(max = 200) String nameVi,
            @Size(max = 200) String nameEn, Boolean active, Integer sortOrder, Integer version) {
    }

    @GetMapping("/pipeline-templates")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_CONFIG_VIEW)
    public List<TemplateView> list() {
        return templates.list();
    }

    @GetMapping("/pipeline-templates/{id}")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_CONFIG_VIEW)
    public TemplateView get(@PathVariable UUID id) {
        return templates.get(id);
    }

    @PostMapping("/pipeline-templates")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_CONFIG_MANAGE)
    public ResponseEntity<TemplateView> create(@Valid @RequestBody CreateTemplateRequest req) {
        TemplateView t = templates.create(req.code(), req.name(), Boolean.TRUE.equals(req.isDefault()),
                req.stages().stream().map(StageRequest::input).toList());
        return ResponseEntity.created(URI.create("/api/v1/recruitment/pipeline-templates/" + t.id())).body(t);
    }

    @PutMapping("/pipeline-templates/{id}")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_CONFIG_MANAGE)
    public TemplateView update(@PathVariable UUID id, @Valid @RequestBody UpdateTemplateRequest req) {
        return templates.update(id, req.name(), req.isDefault(), req.status(), req.version());
    }

    @PostMapping("/pipeline-templates/{id}/stages")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_CONFIG_MANAGE)
    public StageView addTemplateStage(@PathVariable UUID id, @Valid @RequestBody StageRequest req) {
        return templates.addTemplateStage(id, req.input());
    }

    @PutMapping("/pipeline-stages/{stageId}")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_CONFIG_MANAGE)
    public StageView updateStage(@PathVariable UUID stageId, @Valid @RequestBody UpdateStageRequest req) {
        return templates.updateStage(stageId, req.nameVi(), req.nameEn(), req.seq(), req.active(), req.version());
    }

    /** The effective pipeline of an opening: template stages plus the stages added to the opening. */
    @GetMapping("/openings/{openingId}/pipeline")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_VIEW)
    public List<StageView> openingPipeline(@PathVariable UUID openingId) {
        return templates.openingPipeline(openingId);
    }

    /** A stage for this opening only (the recruiter; BR-REC-027). */
    @PostMapping("/openings/{openingId}/stages")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_MANAGE)
    public StageView addOpeningStage(@PathVariable UUID openingId, @Valid @RequestBody StageRequest req) {
        return templates.addOpeningStage(openingId, req.input());
    }

    @GetMapping("/reason-codes")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_VIEW)
    public List<ReasonCode> reasonCodes(@RequestParam String kind) {
        return reasons.list(kind);
    }

    @PutMapping("/reason-codes")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_CONFIG_MANAGE)
    public ReasonCode saveReason(@Valid @RequestBody ReasonRequest req) {
        return reasons.save(req.kind(), req.code(), req.nameVi(), req.nameEn(), req.active(), req.sortOrder(),
                req.version());
    }
}
