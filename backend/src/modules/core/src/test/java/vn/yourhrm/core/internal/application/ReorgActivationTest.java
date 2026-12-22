package vn.yourhrm.core.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.core.internal.application.OrgUnitService.Attributes;
import vn.yourhrm.core.internal.application.ReorgStore.Change;
import vn.yourhrm.core.internal.application.ReorgStore.Pkg;

/** Attribute derivation of package changes (BR-CORE-013/014), without a database. */
class ReorgActivationTest {

    static final UUID LE = UUID.randomUUID();
    static final UUID TYPE = UUID.randomUUID();
    static final UUID PARENT = UUID.randomUUID();
    static final UUID CC = UUID.randomUUID();
    static final UUID MGR = UUID.randomUUID();
    static final UUID MPOS = UUID.randomUUID();

    static final Attributes BEFORE = new Attributes("Phòng A", "Dept A", TYPE, PARENT, LE, null, CC, MGR, 3, MPOS);

    static Change change(String type, Map<String, Object> attrs, UUID target, UUID newParent) {
        return new Change(UUID.randomUUID(), 1, type, UUID.randomUUID(), target, newParent, attrs, "PENDING", null);
    }

    static Pkg pkg() {
        return new Pkg(UUID.randomUUID(), "RO-1", "Gói", null, LocalDate.of(2027, 1, 1), LE, false, null, "DRAFT", null,
                Map.of(), null, null, null, null, null, null, null, null, null, null, null, null, null, 0);
    }

    @Test
    void aNewUnitTakesThePackageLegalEntityUnlessGiven() {
        Map<String, Object> m = Map.of("code", "NEW", "nameVi", "Mới", "typeId", TYPE.toString(), "sortOrder", 7);
        Attributes a = ReorgActivation.createAttributes(pkg(), change("CREATE", m, null, PARENT));
        assertThat(a.legalEntityId()).isEqualTo(LE);
        assertThat(a.parentId()).isEqualTo(PARENT);
        assertThat(a.typeId()).isEqualTo(TYPE);
        assertThat(a.sortOrder()).isEqualTo(7);
        assertThat(a.managerPositionId()).isNull();
    }

    @Test
    void renameKeepsTheEnglishNameUnlessItIsInTheChange() {
        Attributes a = ReorgActivation.changed(change("RENAME", Map.of("nameVi", "Phòng B"), null, null), BEFORE);
        assertThat(a.nameVi()).isEqualTo("Phòng B");
        assertThat(a.nameEn()).isEqualTo("Dept A");
        assertThat(a.costCentreId()).isEqualTo(CC);
    }

    @Test
    void presentKeysOverrideEvenAsNull() {
        Map<String, Object> m = new HashMap<>();
        m.put("managerUserId", null);
        Attributes a = ReorgActivation.changed(change("CHANGE_MANAGER", m, null, null), BEFORE);
        assertThat(a.managerUserId()).isNull();
        assertThat(a.managerPositionId()).isEqualTo(MPOS); // absent key: unchanged
    }

    @Test
    void moveOnlyChangesTheParent() {
        UUID newParent = UUID.randomUUID();
        Attributes a = ReorgActivation.changed(change("MOVE", Map.of(), null, newParent), BEFORE);
        assertThat(a).isEqualTo(new Attributes("Phòng A", "Dept A", TYPE, newParent, LE, null, CC, MGR, 3, MPOS));
    }

    @Test
    void closingChangesAreNotAttributeChanges() {
        assertThatThrownBy(() -> ReorgActivation.changed(change("MERGE", Map.of(), UUID.randomUUID(), null), BEFORE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void closingSourcesGroupMergeSplitAndDissolveBySourceUnit() {
        Change merge = change("MERGE", Map.of(), UUID.randomUUID(), null);
        Change rename = change("RENAME", Map.of("nameVi", "x"), null, null);
        Change splitA = new Change(UUID.randomUUID(), 3, "SPLIT", merge.orgUnitId(), UUID.randomUUID(), null, Map.of(),
                "PENDING", null);
        assertThat(ReorgActivation.closingSources(List.of(merge, rename, splitA)))
                .containsOnlyKeys(merge.orgUnitId())
                .extractingByKey(merge.orgUnitId()).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .hasSize(2);
    }
}
