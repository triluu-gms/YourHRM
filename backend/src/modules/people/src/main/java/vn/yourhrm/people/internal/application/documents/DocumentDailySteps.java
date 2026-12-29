package vn.yourhrm.people.internal.application.documents;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.people.internal.application.profile.ProfileDocumentJobService.DailyStep;

/**
 * The documents stream's steps of the People daily job (Dev2 ppl-p2), in order: e-signature follow-up
 * (BR-PPL-058 / 134), document retention and purge (NFR-PPL-012), retention purge of former employees (BR-PPL-154).
 */
@Configuration(proxyBeanMethods = false)
class DocumentDailySteps {

    @Bean
    DailyStep esignRefreshStep(EContractService esign) {
        return step("esignRefresh", esign::refreshOpen);
    }

    @Bean
    DailyStep documentRetentionStep(EmployeeDocumentService documents) {
        return step("documentRetention", today -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("retentionSet", documents.computeRetention(today));
            out.put("purged", documents.purgeDue(today, "daily:" + today).purged());
            return out;
        });
    }

    @Bean
    DailyStep retentionPurgeStep(RetentionPurgeService purge) {
        return step("retentionPurge", today -> {
            var r = purge.runDue(today, "daily:" + today);
            return Map.of("restricted", r.restricted(), "full", r.full(), "held", r.heldBack());
        });
    }

    private static DailyStep step(String name, java.util.function.Function<LocalDate, Object> work) {
        return new DailyStep() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Object run(LocalDate today) {
                return work.apply(today);
            }
        };
    }
}
