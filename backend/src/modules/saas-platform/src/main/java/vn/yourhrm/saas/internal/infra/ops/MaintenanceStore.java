package vn.yourhrm.saas.internal.infra.ops;

import java.util.List;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Housekeeping SQL of the SaaS scheduler (DESIGN §10.2): not tenant work, so it runs as platform work
 * ({@link PlatformContext}, empty tenant context) through the SECURITY DEFINER functions of migration
 * {@code saas/V202612081600}, each call in its own SaaS transaction.
 */
@Repository
public class MaintenanceStore {

    /** What one outbox / inbox table got: partitions created, dropped, and expired ones kept (still needed or busy). */
    public record PartitionResult(String parent, int created, int dropped, int kept) {
    }

    private final SaasDb db;
    private final TransactionTemplate tx;

    public MaintenanceStore(SaasDb db, @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm) {
        this.db = db;
        this.tx = new TransactionTemplate(saasTm);
    }

    public List<PartitionResult> busPartitions(int daysAhead, int outboxKeepDays, int inboxKeepDays) {
        return platform("saas-bus-partitions", () -> db.jdbc().sql("""
                        select parent, created, dropped, kept from saas.maintain_bus_partitions(:ahead, :outbox, :inbox)""")
                .param("ahead", daysAhead).param("outbox", outboxKeepDays).param("inbox", inboxKeepDays)
                .query((rs, n) -> new PartitionResult(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)))
                .list());
    }

    /** Missing monthly partitions of {@code saas.usage_record}; returns how many were created. */
    public int usagePartitions(int monthsAhead) {
        return platform("saas-partitions", () -> db.jdbc().sql("select saas.maintain_partitions(:n)")
                .param("n", monthsAhead).query(Integer.class).single());
    }

    /** One batch of finished jobs deleted; returns how many. */
    public int purgeFinishedJobs(int keepDays, int batch) {
        return platform("saas-job-purge", () -> db.jdbc().sql("select saas.purge_finished_jobs(:d, :n)")
                .param("d", keepDays).param("n", batch).query(Integer.class).single());
    }

    private <T> T platform(String purpose, Supplier<T> work) {
        try {
            return PlatformContext.call(purpose, () -> tx.execute(s -> work.get()));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
