package vn.yourhrm.people.internal.web.position;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.position.PositionIncumbencyService;
import vn.yourhrm.people.internal.application.position.PositionIncumbencyService.Occupancy;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Dev1 ppl-p2, BR-PPL-038: position incumbents and vacancy / over-budget state against Core's FTE budget, by org unit
 * or by position. Holders are listed only within the caller's scope of {@code hr.position_incumbency.view}.
 */
@Baseline("baseline.people.master")
@RestController
@RequestMapping("/api/v1/people/positions")
class PositionIncumbencyController {

    private final PositionIncumbencyService service;
    private final BusinessClock clock;

    PositionIncumbencyController(PositionIncumbencyService service, BusinessClock clock) {
        this.service = service;
        this.clock = clock;
    }

    @GetMapping("/occupancy")
    @RequiresPermission(PeoplePermissions.POSITION_INCUMBENCY_VIEW)
    public List<Occupancy> occupancy(@RequestParam(name = "orgUnitId", required = false) UUID orgUnitId,
            @RequestParam(name = "positionId", required = false) List<UUID> positionIds,
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        if (orgUnitId == null && (positionIds == null || positionIds.isEmpty())) {
            throw ApiException.unprocessable("filter-required", "Give an orgUnitId or one or more positionId");
        }
        if (positionIds != null && positionIds.size() > 500) {
            throw ApiException.unprocessable("too-many-positions", "At most 500 positions per request");
        }
        return service.occupancy(orgUnitId, positionIds, asOf == null ? clock.today() : asOf);
    }

    @GetMapping("/{positionId}/holders")
    @RequiresPermission(PeoplePermissions.POSITION_INCUMBENCY_VIEW)
    public Occupancy holders(@PathVariable UUID positionId,
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return service.occupancy(null, List.of(positionId), asOf == null ? clock.today() : asOf).getFirst();
    }
}
