package vn.yourhrm.support;

import java.util.List;
import java.util.UUID;
import vn.yourhrm.core.api.CustomFieldTargetCatalogue;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.crypto.SubjectKeys;

/**
 * A pretend People target for custom fields (tests only, CORE-P2-12): {@code hr.test_subject} is a record tied to one
 * person (the record id is the person id), so its P3 values are sealed with that person's subject key. People has not
 * registered its real targets yet ({@code CORE-INTEGRATE} in {@code CoreCustomFieldTargets}).
 */
public class TestCustomFieldTargets implements CustomFieldTargetCatalogue {

    public static final String TABLE = "test_subject";

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<CustomFieldTarget> targets() {
        return List.of(CustomFieldTarget.subjectBound(TABLE, "Hồ sơ người (test)", "Person record (test)",
                "core.org_unit.view", "core.org_unit.update", SubjectKeys.PERSON));
    }

    @Override
    public AuthorizationTarget authorizationTarget(String table, UUID recordId) {
        return AuthorizationTarget.tenant();
    }
}
