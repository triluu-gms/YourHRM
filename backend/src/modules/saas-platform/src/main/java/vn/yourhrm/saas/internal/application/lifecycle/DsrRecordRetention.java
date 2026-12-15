package vn.yourhrm.saas.internal.application.lifecycle;

import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.lifecycle.RetentionRunStore;
import vn.yourhrm.shared.common.privacy.RetentionHandler;

/**
 * SaaS's own retention category {@value #CATEGORY}: closed data subject requests (COMPLETED / REJECTED) keep their
 * status, dates, fan-out outcome and evidence references as proof of compliance, but the free text (the subject's
 * description, the DPO's note) is cleared once the retention period after closing is over (anchor RECORD_DATE). Any
 * policy action other than PURGE / ANONYMISE is treated as ANONYMISE: the request row itself is the evidence.
 */
@Component
class DsrRecordRetention implements RetentionHandler {

    static final String CATEGORY = "PRIVACY_DSR_RECORD";

    private final RetentionRunStore store;
    private final TransactionTemplate tx;

    DsrRecordRetention(RetentionRunStore store, @Qualifier(SaasDb.TX) PlatformTransactionManager tm) {
        this.store = store;
        this.tx = new TransactionTemplate(tm);
    }

    @Override
    public String module() {
        return "saas";
    }

    @Override
    public Set<String> categories() {
        return Set.of(CATEGORY);
    }

    @Override
    public Result apply(Request r) {
        long[] n = tx.execute(st -> store.dsrPastRetention(r.cutoff(), r.heldSubjects(), !r.dryRun()));
        return new Result(n[0], n[1], n[2], "closed requests with free text: anonymised description / note");
    }
}
