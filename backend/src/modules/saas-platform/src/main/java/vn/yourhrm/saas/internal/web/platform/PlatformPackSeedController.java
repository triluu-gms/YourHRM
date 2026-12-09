package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_AUTHOR;

import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.platform.PackSeedService;
import vn.yourhrm.saas.internal.application.platform.PackSeedService.LoadReport;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** The initial legal-pack load (US-SAAS-036): a bundled or posted seed into a DRAFT pack, then P10 as usual. */
@RestController
@RequestMapping("/api/v1/platform/legal-packs")
class PlatformPackSeedController {

    private final PackSeedService seeds;

    PlatformPackSeedController(PackSeedService seeds) {
        this.seeds = seeds;
    }


    /** Loads a bundled seed ({@code seed=vn-initial-2026}) or the seed in the body into a DRAFT pack. */
    @PostMapping("/{packId}/seed")
    @RequiresPlatformRole(LEGAL_AUTHOR)
    public LoadReport seed(@PathVariable UUID packId, @RequestParam(required = false) String seed,
            @RequestBody(required = false) PackSeedService.Seed body) {
        return OperatorCall.call(() -> seed != null ? seeds.load(packId, seed, seeds.bundled(seed))
                : seeds.load(packId, body == null ? null : body.code(), body));
    }
}
