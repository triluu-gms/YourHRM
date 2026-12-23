package vn.yourhrm.core.internal.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.PositionHolders.Holder;
import vn.yourhrm.core.api.Positions.ControlResult;
import vn.yourhrm.core.internal.application.PositionService;
import vn.yourhrm.core.internal.application.PositionService.Attributes;
import vn.yourhrm.core.internal.application.PositionService.OccupancyReport;
import vn.yourhrm.core.internal.application.PositionService.PositionView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Positions (BR-CORE-022..024, P-03; Dev1 core-p2): effective-dated seats, status changes, occupancy and the
 * position-control check. Reads are scoped by {@code core.position.view}; writes need {@code core.position.create} /
 * {@code .update} on the org unit (checked by the service).
 */
@RestController
@RequestMapping("/api/v1/core/positions")
class PositionController {

    private final PositionService positions;

    PositionController(PositionService positions) {
        this.positions = positions;
    }

    record AttributesRequest(
            @Size(max = 200) String titleOverride,
            @NotNull UUID jobTitleId,
            @NotNull UUID orgUnitId,
            UUID locationId,
            UUID costCentreId,
            UUID reportsToPositionId,
            UUID gradeMinId,
            UUID gradeMaxId,
            @DecimalMin("0") @DecimalMax("9999.99") BigDecimal fteBudget,
            @Pattern(regexp = "PROPOSED|ACTIVE|FROZEN|CLOSED") String status,
            Boolean critical) {

        Attributes toAttributes() {
            return new Attributes(titleOverride, jobTitleId, orgUnitId, locationId, costCentreId, reportsToPositionId,
                    gradeMinId, gradeMaxId, fteBudget, status, critical);
        }
    }

    record CreatePositionRequest(@NotBlank @Pattern(regexp = "^[A-Za-z0-9_.-]{1,40}$") String code, LocalDate validFrom,
            @NotNull @Valid AttributesRequest attributes) {
    }

    record ChangePositionRequest(@NotNull LocalDate effectiveFrom, @NotNull @Valid AttributesRequest attributes,
            @NotNull Integer version) {
    }

    record StatusRequest(@NotNull LocalDate effectiveFrom,
            @NotNull @Pattern(regexp = "PROPOSED|ACTIVE|FROZEN|CLOSED") String status, @NotNull Integer version) {
    }

    @GetMapping
    @RequiresPermission(CorePermissions.POSITION_VIEW)
    public List<PositionView> list(
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(name = "orgUnitId", required = false) UUID orgUnitId,
            @RequestParam(name = "includeSubtree", defaultValue = "false") boolean includeSubtree,
            @RequestParam(name = "legalEntityId", required = false) UUID legalEntityId,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "q", required = false) String q) {
        return positions.list(asOf, orgUnitId, includeSubtree, legalEntityId, status, q);
    }

    /** BR-CORE-024: budget, filled, vacant and in-recruitment per position (and totals). */
    @GetMapping("/occupancy")
    @RequiresPermission(CorePermissions.POSITION_VIEW)
    public OccupancyReport occupancy(
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(name = "orgUnitId", required = false) UUID orgUnitId,
            @RequestParam(name = "legalEntityId", required = false) UUID legalEntityId,
            @RequestParam(name = "holders", defaultValue = "false") boolean holders) {
        return positions.occupancy(asOf, orgUnitId, legalEntityId, holders);
    }

    /** BR-CORE-023: what position control says about assigning {@code fte} to a position (for the assignment form). */
    @GetMapping("/control-check")
    @RequiresPermission(CorePermissions.POSITION_VIEW)
    public ControlResult controlCheck(@RequestParam("legalEntityId") UUID legalEntityId,
            @RequestParam(name = "positionId", required = false) UUID positionId,
            @RequestParam(name = "fte", required = false) BigDecimal fte,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "excludingEmploymentId", required = false) UUID excludingEmploymentId) {
        return positions.checkAssignment(legalEntityId, positionId, fte, from, excludingEmploymentId);
    }

    @GetMapping("/{positionId}")
    @RequiresPermission(CorePermissions.POSITION_VIEW)
    public PositionView get(@PathVariable UUID positionId,
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return positions.get(positionId, asOf);
    }

    @GetMapping("/{positionId}/versions")
    @RequiresPermission(CorePermissions.POSITION_VIEW)
    public List<PositionView> history(@PathVariable UUID positionId) {
        return positions.history(positionId);
    }

    @GetMapping("/{positionId}/holders")
    @RequiresPermission(CorePermissions.POSITION_VIEW)
    public List<Holder> holders(@PathVariable UUID positionId,
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return positions.holdersOf(positionId, asOf);
    }

    @PostMapping
    @RequiresPermission(CorePermissions.POSITION_CREATE)
    public ResponseEntity<PositionView> create(@Valid @RequestBody CreatePositionRequest req) {
        PositionView created = positions.create(req.code(), req.validFrom(), req.attributes().toAttributes());
        return ResponseEntity.created(URI.create("/api/v1/core/positions/" + created.id())).body(created);
    }

    @PostMapping("/{positionId}/versions")
    @RequiresPermission(CorePermissions.POSITION_UPDATE)
    public PositionView changeFrom(@PathVariable UUID positionId, @Valid @RequestBody ChangePositionRequest req) {
        return positions.changeFrom(positionId, req.effectiveFrom(), req.attributes().toAttributes(), req.version());
    }

    /** Freeze, reactivate, activate a proposal or close (an occupied seat cannot be closed). */
    @PostMapping("/{positionId}/status")
    @RequiresPermission(CorePermissions.POSITION_UPDATE)
    public PositionView changeStatus(@PathVariable UUID positionId, @Valid @RequestBody StatusRequest req) {
        return positions.changeStatus(positionId, req.effectiveFrom(), req.status(), req.version());
    }

    @DeleteMapping("/{positionId}/versions/{versionId}")
    @RequiresPermission(CorePermissions.POSITION_UPDATE)
    public PositionView removePlannedVersion(@PathVariable UUID positionId, @PathVariable UUID versionId,
            @RequestParam("version") int version) {
        return positions.removePlannedVersion(positionId, versionId, version);
    }
}
