package vn.yourhrm.core.internal.application;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.CustomFieldTargetCatalogue;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;

/**
 * Core's entities that carry custom fields (BR-CORE-086): org units, locations and legal entities.
 * People's employee / assignment targets are declared by People.
 * CORE-INTEGRATE: People (not a core dev) — declare {@code hr.person}, {@code hr.employment}, {@code hr.assignment}
 * as a {@link CustomFieldTargetCatalogue} bean and call {@code CustomFields} from the employee screens / import.
 */
@Component
class CoreCustomFieldTargets implements CustomFieldTargetCatalogue {

    @Override
    public String module() {
        return "core";
    }

    @Override
    public List<CustomFieldTarget> targets() {
        return List.of(
                new CustomFieldTarget("org_unit", "Đơn vị tổ chức", "Org unit", CorePermissions.ORG_UNIT_VIEW,
                        CorePermissions.ORG_UNIT_UPDATE),
                new CustomFieldTarget("location", "Địa điểm", "Location", CorePermissions.LOCATION_VIEW,
                        CorePermissions.LOCATION_UPDATE),
                new CustomFieldTarget("legal_entity", "Pháp nhân", "Legal entity", CorePermissions.LEGAL_ENTITY_VIEW,
                        CorePermissions.LEGAL_ENTITY_UPDATE));
    }

    @Override
    public AuthorizationTarget authorizationTarget(String table, UUID recordId) {
        return switch (table) {
            case "org_unit" -> new AuthorizationTarget.OrgUnit(recordId);
            case "location" -> new AuthorizationTarget.Location(recordId);
            case "legal_entity" -> new AuthorizationTarget.LegalEntity(recordId);
            default -> AuthorizationTarget.tenant();
        };
    }
}
