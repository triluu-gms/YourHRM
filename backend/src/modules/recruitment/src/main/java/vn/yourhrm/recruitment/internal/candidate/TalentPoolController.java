package vn.yourhrm.recruitment.internal.candidate;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.candidate.TalentPoolService.MemberView;
import vn.yourhrm.recruitment.internal.candidate.TalentPoolService.PoolView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Talent pools and members (BR-REC-024). Inviting a member to an opening: POST /applications, source TALENT_POOL. */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/talent-pools")
class TalentPoolController {

    private final TalentPoolService pools;

    TalentPoolController(TalentPoolService pools) {
        this.pools = pools;
    }

    record PoolRequest(@NotBlank @Size(max = 40) String code, @NotBlank @Size(max = 200) String nameVi,
            @Size(max = 200) String nameEn, @Size(max = 1000) String description) {
    }

    record PoolUpdate(@Size(max = 200) String nameVi, @Size(max = 200) String nameEn,
            @Size(max = 1000) String description, String status, @NotNull Integer version) {
    }

    record MemberRequest(@NotNull UUID candidateId, @Size(max = 30) List<@Size(max = 60) String> tags) {
    }

    @GetMapping
    @RequiresPermission(RecruitmentPermissions.TALENT_POOL_VIEW)
    public List<PoolView> list() {
        return pools.list();
    }

    @PostMapping
    @RequiresPermission(RecruitmentPermissions.TALENT_POOL_MANAGE)
    public ResponseEntity<PoolView> create(@Valid @RequestBody PoolRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(pools.create(r.code(), r.nameVi(), r.nameEn(), r.description()));
    }

    @PutMapping("/{id}")
    @RequiresPermission(RecruitmentPermissions.TALENT_POOL_MANAGE)
    public PoolView update(@PathVariable UUID id, @Valid @RequestBody PoolUpdate r) {
        return pools.update(id, r.nameVi(), r.nameEn(), r.description(), r.status(), r.version());
    }

    @GetMapping("/{id}/members")
    @RequiresPermission(RecruitmentPermissions.TALENT_POOL_VIEW)
    public List<MemberView> members(@PathVariable UUID id, @RequestParam(required = false) List<String> tags,
            @RequestParam(required = false) List<String> skills,
            @RequestParam(defaultValue = "false") boolean includeLapsed) {
        return pools.members(id, tags, skills, includeLapsed);
    }

    @PostMapping("/{id}/members")
    @RequiresPermission(RecruitmentPermissions.TALENT_POOL_MANAGE)
    public ResponseEntity<MemberView> add(@PathVariable UUID id, @Valid @RequestBody MemberRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(pools.add(id, r.candidateId(), r.tags()));
    }

    @DeleteMapping("/{id}/members/{candidateId}")
    @RequiresPermission(RecruitmentPermissions.TALENT_POOL_MANAGE)
    public ResponseEntity<Void> remove(@PathVariable UUID id, @PathVariable UUID candidateId) {
        pools.remove(id, candidateId);
        return ResponseEntity.noContent().build();
    }
}
