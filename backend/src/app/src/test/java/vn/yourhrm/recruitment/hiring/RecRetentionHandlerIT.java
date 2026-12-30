package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.shared.common.privacy.RetentionHandler;
import vn.yourhrm.shared.common.privacy.RetentionHandler.Request;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;

/**
 * NFR-REC-009 / BR-REC-061 (P2C): the SaaS retention scheduler drives Recruitment's anonymisation through the
 * {@link RetentionHandler} SPI: cut-off from the policy, platform legal holds skipped, dry run counts only, open
 * applications and hired candidates kept.
 */
class RecRetentionHandlerIT extends IntegrationTest {

    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);

    @Autowired
    List<RetentionHandler> handlers;

    @Test
    void candidateCategoryAnonymisesUnsuccessfulApplicantsPastTheCutoff() throws Exception {
        HiringFixtures.World w = rec.world("rec-retention", RecruitmentPermissions.PRIVACY_VIEW);
        RetentionHandler h = handlers.stream().filter(x -> x.module().equals("rec")).findFirst().orElseThrow();
        assertThat(h.categories()).contains("CANDIDATE", "CANDIDATE_TALENT_POOL");
        UUID[] ro = rec.requisition(w, 1);
        UUID old = rejectedTwoYearsAgo(w, ro[1], "Cũ một");
        UUID heldByPlatform = rejectedTwoYearsAgo(w, ro[1], "Cũ hai");
        UUID open = rec.candidate(w, "Đang ứng tuyển");
        ADMIN.update("""
                insert into rec.application (tenant_id, candidate_id, job_opening_id, source_channel)
                values (?, ?, ?, 'CAREER_SITE')""", w.tenant(), open, ro[1]);
        ADMIN.update("update rec.candidate set created_at = now() - interval '3 years' where id = ?", open);
        LocalDate cutoff = LocalDate.now().minusMonths(12);

        var dry = in(w, () -> h.apply(new Request("CANDIDATE", "ANONYMISE", "LAST_ACTIVITY", cutoff,
                Set.of(heldByPlatform), true)));
        assertThat(dry.eligible()).isEqualTo(2);
        assertThat(dry.held()).isEqualTo(1);
        assertThat(dry.applied()).isZero();
        assertThat(status(old)).isEqualTo("ACTIVE");

        // nobody has talent-pool consent: that category finds nothing
        var pool = in(w, () -> h.apply(new Request("CANDIDATE_TALENT_POOL", "ANONYMISE", "LAST_ACTIVITY", cutoff,
                Set.of(), false)));
        assertThat(pool.eligible()).isZero();

        var done = in(w, () -> h.apply(new Request("CANDIDATE", "CRYPTO_SHRED", "LAST_ACTIVITY", cutoff,
                Set.of(heldByPlatform), false)));
        assertThat(done.applied()).isEqualTo(1);
        assertThat(status(old)).isEqualTo("ANONYMISED");
        assertThat(status(heldByPlatform)).isEqualTo("ACTIVE");
        assertThat(status(open)).isEqualTo("ACTIVE");

        // a cut-off before the last activity keeps everyone
        var none = in(w, () -> h.apply(new Request("CANDIDATE", "ANONYMISE", "LAST_ACTIVITY",
                LocalDate.now().minusYears(5), Set.of(), false)));
        assertThat(none.eligible()).isZero();
    }

    UUID rejectedTwoYearsAgo(HiringFixtures.World w, UUID opening, String name) {
        UUID c = rec.candidate(w, name);
        ADMIN.update("update rec.candidate set created_at = now() - interval '3 years' where id = ?", c);
        ADMIN.update("""
                insert into rec.application (tenant_id, candidate_id, job_opening_id, source_channel, status,
                       rejection_reason_code, decided_by, applied_at, closed_at)
                values (?, ?, ?, 'CAREER_SITE', 'REJECTED', 'NOT_FIT', ?, now() - interval '2 years',
                        now() - interval '2 years')""", w.tenant(), c, opening, w.hr().userId());
        return c;
    }

    String status(UUID c) {
        return ADMIN.queryForObject("select status from rec.candidate where id = ?", String.class, c);
    }

    static <T> T in(HiringFixtures.World w, java.util.concurrent.Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(w.tenant(), null, null, "retention", null), op);
    }
}
