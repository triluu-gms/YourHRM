package vn.yourhrm.payroll.internal.application.closeblock;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks.Outcome;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks.Rule;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.closeblock.CloseBlockStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The close blockers of a run (BR-PAY-080) as the hook of {@code RunService.close}: counts what the configured rules
 * ask for, logs the attempt in {@code pay.close_block_check} (in its own transaction, so a refused close is logged
 * too) and refuses the close with 409 {@code close-blocked} when a BLOCK rule fired. With no rule configured nothing
 * is counted, logged or refused (P1 behaviour).
 */
@Component
public class CloseBlockPolicy {

    private final CloseBlockStore store;
    private final TransactionTemplate logTx;

    CloseBlockPolicy(CloseBlockStore store, @Qualifier(PayDb.TX) PlatformTransactionManager payTransactionManager) {
        this.store = store;
        this.logTx = new TransactionTemplate(payTransactionManager);
        this.logTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Evaluates the rules on the run (in the caller's transaction); PASSED with no finding when none is active. */
    public Outcome evaluate(RunRow run) {
        Map<String, Rule> rules = CloseBlocks.effective(store.rulesFor(run.legalEntityId()), run.legalEntityId());
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String code : CloseBlocks.active(rules)) {
            counts.put(code, count(code, run));
        }
        return CloseBlocks.evaluate(rules, counts);
    }

    /** The close hook: evaluate, log, refuse when blocked. */
    public Outcome enforce(RunRow run) {
        Outcome o = evaluate(run);
        if (o.findings().isEmpty()) {
            return o;
        }
        if (o.blocked()) {
            logTx.executeWithoutResult(s -> store.logCheck(run.id(), run.legalEntityId(), o.outcome(), o.findings()));
            List<String> fired = o.findings().stream()
                    .filter(f -> f.fired() && CloseBlocks.BLOCK.equals(f.level())).map(CloseBlocks.Finding::code)
                    .toList();
            throw new ApiException(HttpStatus.CONFLICT, "close-blocked", "The run cannot be closed: "
                    + String.join(", ", fired), Map.of("blockers", fired));
        }
        store.logCheck(run.id(), run.legalEntityId(), o.outcome(), o.findings());
        return o;
    }

    private int count(String code, RunRow run) {
        return switch (code) {
            case CloseBlocks.BANK_FILE_MISSING -> positive(run.netTotal()) && !store.bankFileExists(run.id()) ? 1 : 0;
            case CloseBlocks.GL_NOT_EXPORTED -> store.glExported(run.id()) ? 0 : 1;
            case CloseBlocks.SI_DECLARATION_MISSING -> (positive(run.siEeTotal()) || positive(run.siErTotal()))
                    && !store.siDeclared(run.legalEntityId(), run.periodMonth()) ? 1 : 0;
            case CloseBlocks.PIT_DECLARATION_MISSING -> positive(run.pitTotal())
                    && !store.pitDeclared(run.legalEntityId(), run.taxMonth()) ? 1 : 0;
            case CloseBlocks.PAYSLIPS_NOT_PUBLISHED -> store.unpublishedPayslips(run.id());
            case CloseBlocks.UNRESOLVED_EXCEPTIONS -> store.flaggedEmployees(run.id());
            case CloseBlocks.VARIANCE_ABOVE_THRESHOLD, CloseBlocks.FX_DEFAULT_POLICY,
                    CloseBlocks.PIT_RETRO_ORIGIN_PARAMS_MISSING, CloseBlocks.BANK_ACCOUNTS_ABOVE_LIMIT,
                    CloseBlocks.RETRO_PAID_ON_REVERSED_ORIGIN -> store.employeesWithFinding(run.id(), code);
            case CloseBlocks.BANK_ACCOUNT_MISSING -> store.employeesWithFinding(run.id(), "BANK_MISSING");
            default -> 0;
        };
    }

    private static boolean positive(BigDecimal v) {
        return v != null && v.signum() > 0;
    }
}
