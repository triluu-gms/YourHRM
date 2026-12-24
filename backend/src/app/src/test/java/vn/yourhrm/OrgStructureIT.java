package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.core.api.OrgStructure;
import vn.yourhrm.core.api.OrgStructure.OrgUnitInfo;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/** CORE-P2-39: the {@link OrgStructure} read API as of a date (subtree, ancestors, managers, per legal entity). */
class OrgStructureIT extends IntegrationTest {

    static final LocalDate START = LocalDate.of(2026, 1, 1);
    static final LocalDate MOVE = LocalDate.of(2026, 7, 1);

    @Autowired
    OrgStructure org;

    static <T> T in(UUID tenant, Supplier<T> call) {
        try {
            return TenantContext.callWith(new TenantContext(tenant, null, "people", "t", null), call::get);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void unitsSubtreesAndAncestorsFollowTheEffectiveDate() {
        UUID tenant = FIX.tenant("orgs");
        UUID le = FIX.legalEntity(tenant, "LE");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        OrgUnit root = FIX.orgUnit(tenant, "ROOT", null, le, null, START, null);
        OrgUnit sales = FIX.orgUnit(tenant, "SALES", root, le, null, START, null);
        OrgUnit north = FIX.orgUnit(tenant, "NORTH", sales, le, null, START, null);
        // TEAM sits under NORTH until MOVE, then directly under ROOT
        UUID teamId = UUID.randomUUID();
        ADMIN.update("insert into core.org_unit (tenant_id, id, code) values (?, ?, 'TEAM')", tenant, teamId);
        FIX.orgUnitVersion(tenant, teamId, north, le, null, START, MOVE);
        FIX.orgUnitVersion(tenant, teamId, root, le, null, MOVE, null);
        OrgUnit other = FIX.orgUnit(tenant, "OTHER", null, le2, null, START, null);
        TestUser boss = FIX.user(tenant, "boss@test.local");
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where tenant_id = ? and org_unit_id = ?",
                boss.userId(), tenant, sales.id());
        // NORTH is closed from MOVE
        ADMIN.update("update core.org_unit_version set valid_to = ? where tenant_id = ? and org_unit_id = ?", MOVE,
                tenant, north.id());
        FIX.orgUnitVersion(tenant, north.id(), sales, le, null, MOVE, null);
        ADMIN.update("""
                update core.org_unit_version set status = 'CLOSED' where tenant_id = ? and org_unit_id = ?
                   and valid_from = ?""", tenant, north.id(), MOVE);

        LocalDate before = MOVE.minusDays(1);
        OrgUnitInfo team = in(tenant, () -> org.find(teamId, before)).orElseThrow();
        assertThat(team.code()).isEqualTo("TEAM");
        assertThat(team.parentId()).isEqualTo(north.id());
        assertThat(team.legalEntityId()).isEqualTo(le);
        assertThat(team.typeCode()).isEqualTo("UNIT");
        assertThat(team.depth()).isEqualTo(4);
        assertThat(team.validTo()).isEqualTo(MOVE);
        assertThat(team.active()).isTrue();
        assertThat(in(tenant, () -> org.find(teamId, MOVE)).orElseThrow().parentId()).isEqualTo(root.id());
        assertThat(in(tenant, () -> org.find(teamId, START.minusDays(1)))).isEmpty();
        assertThat(in(tenant, () -> org.find(UUID.randomUUID(), MOVE))).isEmpty();
        assertThat(in(tenant, () -> org.find(north.id(), MOVE)).orElseThrow().active()).isFalse();
        assertThat(in(tenant, () -> org.find(List.of(root.id(), sales.id(), UUID.randomUUID()), MOVE)))
                .containsOnlyKeys(root.id(), sales.id());

        assertThat(in(tenant, () -> org.subtreeIds(sales.id(), before)))
                .containsExactlyInAnyOrder(sales.id(), north.id(), teamId);
        assertThat(in(tenant, () -> org.subtreeIds(sales.id(), MOVE))).containsExactlyInAnyOrder(sales.id(), north.id());
        assertThat(in(tenant, () -> org.subtreeIds(UUID.randomUUID(), MOVE))).isEmpty();
        assertThat(in(tenant, () -> org.isInSubtree(teamId, sales.id(), before))).isTrue();
        assertThat(in(tenant, () -> org.isInSubtree(teamId, sales.id(), MOVE))).isFalse();
        assertThat(in(tenant, () -> org.isInSubtree(sales.id(), sales.id(), MOVE))).isTrue();

        assertThat(in(tenant, () -> org.ancestors(teamId, before)).stream().map(OrgUnitInfo::id).toList())
                .containsExactly(north.id(), sales.id(), root.id());
        assertThat(in(tenant, () -> org.ancestors(teamId, MOVE)).stream().map(OrgUnitInfo::id).toList())
                .containsExactly(root.id());
        assertThat(in(tenant, () -> org.ancestors(root.id(), MOVE))).isEmpty();

        assertThat(in(tenant, () -> org.nearestManagedUnit(teamId, before)).orElseThrow().managerUserId())
                .isEqualTo(boss.userId());
        assertThat(in(tenant, () -> org.nearestManagedUnit(teamId, MOVE))).isEmpty();

        assertThat(in(tenant, () -> org.byLegalEntity(le, MOVE, false)).stream().map(OrgUnitInfo::id).toList())
                .containsExactlyInAnyOrder(root.id(), sales.id(), teamId);
        assertThat(in(tenant, () -> org.byLegalEntity(le, MOVE, true))).hasSize(4);
        assertThat(in(tenant, () -> org.byLegalEntity(le2, MOVE, false)).getFirst().id()).isEqualTo(other.id());

        // another tenant sees nothing
        UUID stranger = FIX.tenant("orgs-x");
        assertThat(in(stranger, () -> org.find(root.id(), MOVE))).isEmpty();
        assertThat(in(stranger, () -> org.subtreeIds(root.id(), MOVE))).isEmpty();
    }
}
