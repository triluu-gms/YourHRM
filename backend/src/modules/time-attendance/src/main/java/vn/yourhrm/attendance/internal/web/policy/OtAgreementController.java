package vn.yourhrm.attendance.internal.web.policy;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.policy.OtAgreementService;
import vn.yourhrm.attendance.internal.application.policy.OtAgreementService.AgreementInput;
import vn.yourhrm.attendance.internal.infra.policy.OtAgreementStore.AgreementRow;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Collective overtime agreements of a legal entity (D-ta-dev3-04, Dev3 ta-p2-r2): the condition of the AUTO overtime
 * detection mode. The signed file is uploaded first through Core ({@code POST /api/v1/core/documents}, type
 * {@value OtAgreementService#DOCUMENT_TYPE}, owner = the legal entity) and cited by its id.
 */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class OtAgreementController {

    private final OtAgreementService agreements;

    OtAgreementController(OtAgreementService agreements) {
        this.agreements = agreements;
    }

    record AgreementBody(String referenceNo, UUID documentId, LocalDate validFrom, LocalDate validTo, String note) {
    }

    record EndBody(LocalDate validTo, Integer version) {
    }

    @GetMapping("/legal-entities/{legalEntityId}/ot-agreements")
    @RequiresPermission(AttendancePermissions.POLICY_VIEW)
    public List<AgreementRow> list(@PathVariable UUID legalEntityId) {
        return agreements.list(legalEntityId);
    }

    @PostMapping("/legal-entities/{legalEntityId}/ot-agreements")
    @RequiresPermission(AttendancePermissions.POLICY_UPDATE)
    public ResponseEntity<AgreementRow> create(@PathVariable UUID legalEntityId, @RequestBody AgreementBody b) {
        return ResponseEntity.status(201).body(agreements.create(legalEntityId, new AgreementInput(b.referenceNo(),
                b.documentId(), b.validFrom(), b.validTo(), b.note())));
    }

    @PostMapping("/ot-agreements/{id}/end")
    @RequiresPermission(AttendancePermissions.POLICY_UPDATE)
    public AgreementRow end(@PathVariable UUID id, @RequestBody EndBody b) {
        return agreements.end(id, b.validTo(), b.version());
    }
}
