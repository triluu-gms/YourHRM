package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.tiermove.TierMoveService;
import vn.yourhrm.saas.internal.application.tiermove.TierMoveService.CloseRequest;
import vn.yourhrm.saas.internal.application.tiermove.TierMoveService.ClusterRequest;
import vn.yourhrm.saas.internal.application.tiermove.TierMoveService.ClusterStatusRequest;
import vn.yourhrm.saas.internal.application.tiermove.TierMoveService.MoveView;
import vn.yourhrm.saas.internal.application.tiermove.TierMoveService.PlanRequest;
import vn.yourhrm.saas.internal.application.tiermove.TierMoveService.SwitchRequest;
import vn.yourhrm.saas.internal.application.tiermove.TierMoveService.VerifyRequest;
import vn.yourhrm.saas.internal.infra.tiermove.TierMoveStore.Cluster;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Operators: clusters and tier moves of tenants (BR-SAAS-022, ADR-0036). */
@RestController
@RequestMapping("/api/v1/platform/ops")
class PlatformTierMoveController {

    private final TierMoveService moves;

    PlatformTierMoveController(TierMoveService moves) {
        this.moves = moves;
    }

    @GetMapping("/clusters")
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<Cluster> clusters() {
        return OperatorCall.call(moves::clusters);
    }

    @PostMapping("/clusters")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(PLATFORM_OPS)
    public Cluster registerCluster(@RequestBody ClusterRequest body) {
        return OperatorCall.call(() -> moves.registerCluster(body));
    }

    @PutMapping("/clusters/{id}/status")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Cluster clusterStatus(@PathVariable String id, @RequestBody ClusterStatusRequest body) {
        return OperatorCall.call(() -> moves.setClusterStatus(id, body));
    }

    @GetMapping("/tier-moves")
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<MoveView> list(@RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) Integer limit) {
        return OperatorCall.call(() -> moves.moves(tenantId, limit));
    }

    @PostMapping("/tenants/{tenantId}/tier-moves")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(PLATFORM_OPS)
    public MoveView plan(@PathVariable UUID tenantId, @RequestBody PlanRequest body) {
        return OperatorCall.call(() -> moves.plan(tenantId, body));
    }

    @PostMapping("/tier-moves/{id}/freeze")
    @RequiresPlatformRole(PLATFORM_OPS)
    public MoveView freeze(@PathVariable UUID id) {
        return OperatorCall.call(() -> moves.freeze(id));
    }

    @PostMapping("/tier-moves/{id}/verify")
    @RequiresPlatformRole(PLATFORM_OPS)
    public MoveView verify(@PathVariable UUID id, @RequestBody VerifyRequest body) {
        return OperatorCall.call(() -> moves.verify(id, body));
    }

    @PostMapping("/tier-moves/{id}/switch")
    @RequiresPlatformRole(PLATFORM_OPS)
    public MoveView switchOver(@PathVariable UUID id, @RequestBody(required = false) SwitchRequest body) {
        return OperatorCall.call(() -> moves.switchOver(id, body));
    }

    @PostMapping("/tier-moves/{id}/rollback")
    @RequiresPlatformRole(PLATFORM_OPS)
    public MoveView rollBack(@PathVariable UUID id, @RequestBody CloseRequest body) {
        return OperatorCall.call(() -> moves.rollBack(id, body));
    }
}
