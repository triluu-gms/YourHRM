package vn.yourhrm.core.internal.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.HeadcountProposalService;
import vn.yourhrm.core.internal.application.HeadcountProposalService.ProposalView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Headcount change proposals from approved staffing plans (C-25, CORE-P2-08): review, apply (overwrite the position
 * FTE budgets from the plan period start) or dismiss. Reads need {@code core.position.view} on the proposal's legal
 * entity; decisions need {@code core.position.update} there, and applying also on each position (checked by the
 * service).
 */
@RestController
@RequestMapping("/api/v1/core/headcount-proposals")
class HeadcountProposalController {

    private final HeadcountProposalService proposals;

    HeadcountProposalController(HeadcountProposalService proposals) {
        this.proposals = proposals;
    }

    record ApplyRequest(List<UUID> lineIds, @Size(max = 1000) String note, @NotNull Integer version) {
    }

    record DismissRequest(@NotBlank @Size(max = 1000) String reason, @NotNull Integer version) {
    }

    @GetMapping
    @RequiresPermission(CorePermissions.POSITION_VIEW)
    public List<ProposalView> list(
            @RequestParam(name = "status", required = false) String status) {
        return proposals.list(status);
    }

    @GetMapping("/{proposalId}")
    @RequiresPermission(CorePermissions.POSITION_VIEW)
    public ProposalView get(@PathVariable UUID proposalId) {
        return proposals.get(proposalId);
    }

    @PostMapping("/{proposalId}/apply")
    @RequiresPermission(CorePermissions.POSITION_UPDATE)
    public ProposalView apply(@PathVariable UUID proposalId, @Valid @RequestBody ApplyRequest req) {
        return proposals.apply(proposalId, req.lineIds(), req.note(), req.version());
    }

    @PostMapping("/{proposalId}/dismiss")
    @RequiresPermission(CorePermissions.POSITION_UPDATE)
    public ProposalView dismiss(@PathVariable UUID proposalId, @Valid @RequestBody DismissRequest req) {
        return proposals.dismiss(proposalId, req.reason(), req.version());
    }
}
