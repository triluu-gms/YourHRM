package vn.yourhrm.recruitment.internal.offer;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.offer.OfferService.DraftCommand;
import vn.yourhrm.recruitment.internal.offer.OfferService.OfferView;
import vn.yourhrm.recruitment.internal.offer.OfferService.RespondCommand;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Offers (BR-REC-040..047). Amounts need {@code rec.offer_compensation.view} (checked in the service). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class OfferController {

    private final OfferService offers;

    OfferController(OfferService offers) {
        this.offers = offers;
    }

    @GetMapping("/applications/{applicationId}/offers")
    @RequiresPermission(RecruitmentPermissions.OFFER_VIEW)
    public List<OfferView> list(@PathVariable UUID applicationId) {
        return offers.forApplication(applicationId);
    }

    @PostMapping("/applications/{applicationId}/offers")
    @RequiresPermission(RecruitmentPermissions.OFFER_MANAGE)
    public ResponseEntity<OfferView> create(@PathVariable UUID applicationId, @RequestBody DraftCommand c) {
        return ResponseEntity.status(201).body(offers.create(applicationId, c));
    }

    @GetMapping("/offers/{id}")
    @RequiresPermission(RecruitmentPermissions.OFFER_VIEW)
    public OfferView get(@PathVariable UUID id) {
        return offers.get(id);
    }

    @PutMapping("/offers/{id}")
    @RequiresPermission(RecruitmentPermissions.OFFER_MANAGE)
    public OfferView update(@PathVariable UUID id, @RequestBody DraftCommand c) {
        return offers.update(id, c);
    }

    @PostMapping("/offers/{id}/simulate")
    @RequiresPermission(RecruitmentPermissions.OFFER_MANAGE)
    public OfferView simulate(@PathVariable UUID id) {
        return offers.simulate(id);
    }

    @PostMapping("/offers/{id}/submit")
    @RequiresPermission(RecruitmentPermissions.OFFER_MANAGE)
    public OfferView submit(@PathVariable UUID id) {
        return offers.submit(id);
    }

    @PostMapping("/offers/{id}/letter")
    @RequiresPermission(RecruitmentPermissions.OFFER_MANAGE)
    public OfferView letter(@PathVariable UUID id) {
        return offers.generateLetter(id);
    }

    @PostMapping("/offers/{id}/send")
    @RequiresPermission(RecruitmentPermissions.OFFER_MANAGE)
    public OfferView send(@PathVariable UUID id) {
        return offers.send(id);
    }

    @PostMapping("/offers/{id}/response")
    @RequiresPermission(RecruitmentPermissions.OFFER_RESPOND)
    public OfferView respond(@PathVariable UUID id, @RequestBody RespondCommand c) {
        return offers.respond(id, c);
    }

    record LinkResponse(String link) {
    }

    /** A candidate portal link to answer the SENT offer, to pass on to the candidate (D-rec-dev3-02). */
    @PostMapping("/offers/{id}/portal-link")
    @RequiresPermission(RecruitmentPermissions.OFFER_MANAGE)
    public LinkResponse portalLink(@PathVariable UUID id) {
        return new LinkResponse(offers.portalLink(id));
    }

    @PostMapping("/offers/{id}/withdraw")
    @RequiresPermission(RecruitmentPermissions.OFFER_MANAGE)
    public OfferView withdraw(@PathVariable UUID id) {
        return offers.withdraw(id);
    }

    @PostMapping("/offers/{id}/renege")
    @RequiresPermission(RecruitmentPermissions.OFFER_MANAGE)
    public OfferView renege(@PathVariable UUID id, @RequestBody Map<String, String> body) {
        return offers.renege(id, body == null ? null : body.get("reasonCode"));
    }
}
