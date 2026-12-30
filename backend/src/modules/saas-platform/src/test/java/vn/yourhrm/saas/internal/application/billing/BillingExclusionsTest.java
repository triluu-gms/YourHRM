package vn.yourhrm.saas.internal.application.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.UsageMetricSource;
import vn.yourhrm.saas.api.UsageMetricSource.Measurement;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore;
import vn.yourhrm.saas.internal.infra.usage.UsageStore;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * D-dev2-20: the add-on metering, the usage report and the period-end invoice run skip a tenant excluded from billing
 * (sandbox); the default bean excludes nobody.
 */
class BillingExclusionsTest {

    static final UUID SANDBOX = UUID.fromString("018f0000-0000-7000-8000-00000000bb01");
    static final UUID BILLED = UUID.fromString("018f0000-0000-7000-8000-00000000bb02");
    static final BillingExclusions ONLY_SANDBOX = SANDBOX::equals;

    @Test
    void theDefaultExcludesNobody() {
        assertThat(new NoBillingExclusions().excluded(SANDBOX)).isFalse();
    }

    @SuppressWarnings("unchecked")
    UsageMeteringService metering(UsageStore usage, UsageMetricSource source) {
        ObjectProvider<UsageMetricSource> sources = mock(ObjectProvider.class);
        when(sources.orderedStream()).thenAnswer(a -> java.util.stream.Stream.of(source));
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        return new UsageMeteringService(sources, usage, JsonMapper.builder().build(), tm, ONLY_SANDBOX);
    }

    @Test
    void addOnMeteringSkipsTheExcludedTenant() {
        UsageStore usage = mock(UsageStore.class);
        when(usage.liveTenants()).thenReturn(List.of(SANDBOX, BILLED));
        UsageMetricSource storage = mock(UsageMetricSource.class);
        when(storage.metric()).thenReturn("STORAGE_GB");
        when(storage.measure(any())).thenReturn(List.of(Measurement.tenantWide(BigDecimal.TEN)));
        var report = metering(usage, storage).meterDay(LocalDate.of(2026, 11, 30));
        assertThat(report.tenants()).isEqualTo(1);
        verify(usage).upsertMetric(eq(BILLED), any(), eq("STORAGE_GB"), any(), any(), any(), anyString(), anyString());
        verify(usage, never()).upsertMetric(eq(SANDBOX), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void theUsageReportOfTheExcludedTenantIsEmpty() {
        UsageStore usage = mock(UsageStore.class);
        var summary = metering(usage, mock(UsageMetricSource.class)).of(SANDBOX, YearMonth.of(2026, 11));
        assertThat(summary.metrics()).isEmpty();
        verify(usage, never()).month(any(), any());
    }

    InvoiceService invoices(InvoiceStore store, CommercialStore commercial) {
        return new InvoiceService(store, commercial, null, null, null, null, null, null, null, null, null, 15, null,
                null, "", false, ONLY_SANDBOX);
    }

    @Test
    void theInvoiceRunSkipsTheExcludedTenant() {
        InvoiceStore store = mock(InvoiceStore.class);
        when(store.billableTenants(any(), any())).thenReturn(List.of(SANDBOX, BILLED));
        List<UUID> drafted = new ArrayList<>();
        var report = invoices(store, mock(CommercialStore.class)).generateDue(LocalDate.of(2026, 12, 1), t -> {
            drafted.add(t);
            return Optional.empty();
        });
        assertThat(drafted).containsExactly(BILLED);
        assertThat(report.skipped()).isEqualTo(2);
    }

    @Test
    void aSingleDraftOfTheExcludedTenantIsRefused() {
        CommercialStore commercial = mock(CommercialStore.class);
        when(commercial.tenant(SANDBOX)).thenReturn(Optional.of(mock(CommercialStore.Tenant.class)));
        assertThatThrownBy(() -> invoices(mock(InvoiceStore.class), commercial).generate(SANDBOX, LocalDate.of(2026, 11, 1)))
                .isInstanceOf(ApiException.class).hasMessageContaining("not billed");
    }
}
