package vn.yourhrm.saas.internal.application.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.billing.BillingExclusions;
import vn.yourhrm.saas.internal.application.entitlement.EntitlementService;
import vn.yourhrm.saas.internal.domain.entitlement.Capabilities;
import vn.yourhrm.saas.internal.infra.SaasInbox;
import vn.yourhrm.saas.internal.infra.usage.UsageStore;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** D-dev2-20: a tenant excluded from billing (sandbox) gets no BILLABLE_PERSON usage row from the month-end snapshot. */
class BillableHeadcountExclusionTest {

    static final UUID SANDBOX = UUID.fromString("018f0000-0000-7000-8000-00000000aa01");
    static final UUID BILLED = UUID.fromString("018f0000-0000-7000-8000-00000000aa02");
    static final UUID LE = UUID.fromString("018f0000-0000-7000-8000-00000000aa03");

    final SaasInbox inbox = mock(SaasInbox.class);
    final UsageStore usage = mock(UsageStore.class);
    final EntitlementService entitlements = mock(EntitlementService.class);
    final BillingExclusions onlySandbox = SANDBOX::equals;
    final BillableHeadcountConsumer consumer = new BillableHeadcountConsumer(inbox, usage, entitlements,
            JsonMapper.builder().build(), onlySandbox);

    boolean deliver(UUID tenant) throws Exception {
        AtomicReference<Boolean> handled = new AtomicReference<>();
        when(inbox.handle(anyString(), any(), anyString(), any())).thenAnswer(a -> {
            handled.set(a.<Supplier<Boolean>>getArgument(3).get());
            return SaasInbox.Outcome.PROCESSED;
        });
        String payload = """
                {"monthEnd":true,"legalEntityId":"%s","snapshotDate":"2026-11-30","activeCount":42,
                 "suspendedCount":1,"preHireCount":0}""".formatted(LE);
        BusEvent e = new BusEvent(UUID.randomUUID(), BillableHeadcountConsumer.EVENT, 1, "hr", tenant, LE, "x", LE,
                Instant.now(), LocalDate.of(2026, 11, 30), null, false, false, payload);
        TenantContext.callWith(new TenantContext(tenant, null, null, "r", null), () -> {
            consumer.handle(e);
            return null;
        });
        return handled.get();
    }

    @Test
    void theExcludedTenantIsNotCounted() throws Exception {
        assertThat(deliver(SANDBOX)).isFalse();
        verifyNoInteractions(entitlements, usage);
    }

    @Test
    void anotherTenantIsStillCounted() throws Exception {
        Capabilities caps = mock(Capabilities.class);
        when(caps.features()).thenReturn(Map.of());
        when(entitlements.capabilities(LE, LocalDate.of(2026, 11, 30))).thenReturn(caps);
        deliver(BILLED);
        verify(entitlements).capabilities(LE, LocalDate.of(2026, 11, 30));
        verify(usage, never()).upsertBillable(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyLong(),
                any(), any());
    }
}
