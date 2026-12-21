package vn.yourhrm.saas.internal.domain.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WebhookEventsTest {

    static WebhookEvents.Source source(Map<String, String> values) {
        return new WebhookEvents.Source() {
            @Override
            public String text(String field) {
                return values.get(field);
            }

            @Override
            public UUID uuid(String field) {
                String v = values.get(field);
                return v == null ? null : UUID.fromString(v);
            }
        };
    }

    @Test
    void mapsOnlyThePublishedStatuses() {
        UUID run = UUID.randomUUID();
        UUID le = UUID.randomUUID();
        assertThat(WebhookEvents.map("pay.PayrollRunStatusChanged", source(Map.of("status", "CALCULATED",
                "runId", run.toString())))).isEmpty();
        var paid = WebhookEvents.map("pay.PayrollRunStatusChanged", source(Map.of("status", "PAID", "runId",
                run.toString(), "legalEntityId", le.toString()))).orElseThrow();
        assertThat(paid.type()).isEqualTo("payroll.paid");
        assertThat(paid.legalEntityId()).isEqualTo(le);
        assertThat(paid.data()).containsEntry("runId", run.toString());
        assertThat(WebhookEvents.map("att.AbsenceChanged", source(Map.of("status", "CANCELLED")))).isEmpty();
        assertThat(WebhookEvents.map("people.ContractChanged", source(Map.of("subtype", "APPENDIX")))).isEmpty();
        assertThat(WebhookEvents.map("people.SalaryChanged", source(Map.of()))).isEmpty();
    }

    @Test
    void theCatalogueIsClosed() {
        assertThat(WebhookEvents.unknown(java.util.List.of("employee.created", "webhook.test", "x.y")))
                .containsExactly("webhook.test", "x.y");
        assertThat(WebhookEvents.subscribable()).extracting(WebhookEvents.EventType::code)
                .contains("employee.created", "payroll.paid").doesNotContain("webhook.test");
        assertThat(WebhookEvents.sourceTypes()).doesNotContain("people.SalaryChanged");
    }
}
