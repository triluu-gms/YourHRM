package vn.yourhrm.payroll.internal.application.opening;

import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.application.inbound.Inbound;
import vn.yourhrm.payroll.internal.infra.PayInbox.Outcome;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.opening.LegacyPayrollStore;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceAdjustments;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceAdjustments.Batch;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceAdjustments.Line;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@code saas.OpeningBalanceAdjustmentApproved} (BR-SAAS-088, US-SAAS-068): the YTD lines of an approved adjustment
 * batch of locked opening balances become {@code pay.ytd_balance} rows with source ADJUSTMENT (the year to date the PIT
 * of later runs and the year-end finalisation add up), then the ledger is marked applied in SaaS. The lines are read
 * through the {@link OpeningBalanceAdjustments} SPI (the event is a pointer). Deduped through Payroll's inbox; an
 * unknown employee fails the delivery (retried, then DEAD for the operator).
 */
@Component
class OpeningAdjustmentConsumer implements BusConsumer {

    static final String NAME = "pay.OpeningBalanceAdjustment";
    static final String EVENT = "saas.OpeningBalanceAdjustmentApproved";
    static final String LEDGER = "YTD";

    record Approved(UUID batchId) {
    }

    private final Inbound inbound;
    private final ObjectProvider<OpeningBalanceAdjustments> adjustments;
    private final ProjectionStore projections;
    private final LegacyPayrollStore store;
    private final JsonMapper json;

    OpeningAdjustmentConsumer(Inbound inbound, ObjectProvider<OpeningBalanceAdjustments> adjustments,
            ProjectionStore projections, LegacyPayrollStore store, JsonMapper json) {
        this.inbound = inbound;
        this.adjustments = adjustments;
        this.projections = projections;
        this.store = store;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(EVENT);
    }

    @Override
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        boolean ours = false;
        for (JsonNode l : p.path("ledgers")) {
            ours |= LEDGER.equals(l.asString());
        }
        if (!ours) {
            return;
        }
        OpeningBalanceAdjustments spi = adjustments.getIfAvailable();
        if (spi == null) {
            throw new IllegalStateException("The SaaS adjustment batches are not available");
        }
        UUID batchId = UUID.fromString(p.path("batchId").asString());
        Batch batch = spi.approved(batchId).orElse(null);
        if (batch == null) {
            return;
        }
        Outcome outcome = inbound.receive(NAME, TenantContext.current().tenantId(), event.eventType(),
                new Approved(batchId), id -> apply(batch));
        if (outcome == Outcome.FAILED) {
            throw new IllegalStateException("Payroll could not apply adjustment batch " + batch.batchNo());
        }
        spi.markApplied(batchId, LEDGER);
    }

    private boolean apply(Batch batch) {
        boolean any = false;
        for (Line l : batch.lines()) {
            if (!LEDGER.equals(l.ledger())) {
                continue;
            }
            UUID emp = projections.employmentByNumber(batch.legalEntityId(), l.employeeNo())
                    .orElseThrow(() -> new IllegalStateException("Employee " + l.employeeNo()
                            + " is not known to Payroll in the legal entity"));
            store.addYtdAdjustment(emp, batch.legalEntityId(), l.month(), l.code(), l.delta());
            any = true;
        }
        return any;
    }
}
