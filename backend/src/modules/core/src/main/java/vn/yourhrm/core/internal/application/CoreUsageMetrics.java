package vn.yourhrm.core.internal.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import vn.yourhrm.saas.api.UsageMetricSource;

/**
 * Core's usage metrics for SaaS metering (BR-SAAS-013; SPI declared by SaaS): ACTIVE_ACCOUNTS = user accounts in status
 * ACTIVE that day, STORAGE_GB = bytes of every stored document version, in GB (2^30), 4 decimals. Each measurement
 * runs in its own read-only Core transaction under the bound tenant (RLS).
 */
@Configuration(proxyBeanMethods = false)
class CoreUsageMetrics {

    @Bean
    UsageMetricSource coreActiveUsers(JdbcClient jdbc, PlatformTransactionManager tm) {
        TransactionTemplate tx = readOnly(tm);
        return new UsageMetricSource() {
            @Override
            public String metric() {
                return "ACTIVE_ACCOUNTS";
            }

            @Override
            public List<Measurement> measure(LocalDate day) {
                Long n = tx.execute(s -> jdbc.sql("select count(*) from core.user_account where status = 'ACTIVE'")
                        .query(Long.class).single());
                return List.of(Measurement.tenantWide(BigDecimal.valueOf(n == null ? 0 : n)));
            }
        };
    }

    @Bean
    UsageMetricSource coreDocumentStorage(JdbcClient jdbc, PlatformTransactionManager tm) {
        TransactionTemplate tx = readOnly(tm);
        return new UsageMetricSource() {
            @Override
            public String metric() {
                return "STORAGE_GB";
            }

            @Override
            public List<Measurement> measure(LocalDate day) {
                Long bytes = tx.execute(s -> jdbc.sql("""
                                select coalesce(sum(size_bytes), 0) from core.document_version
                                 where created_at < (cast(:d as date) + 1)::timestamp at time zone 'Asia/Ho_Chi_Minh'""")
                        .param("d", day).query(Long.class).single());
                long b = bytes == null ? 0 : bytes;
                BigDecimal gb = BigDecimal.valueOf(b).divide(BigDecimal.valueOf(1L << 30), 4, RoundingMode.HALF_UP);
                return List.of(new Measurement(null, null, gb, Map.of("bytes", b)));
            }
        };
    }

    private static TransactionTemplate readOnly(PlatformTransactionManager tm) {
        TransactionTemplate tx = new TransactionTemplate(tm);
        tx.setReadOnly(true);
        return tx;
    }
}
