package vn.yourhrm.saas.internal.domain.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PayloadMaskerTest {

    @Test
    void masksPersonalAndSecretDataButKeepsIdsAndAmounts() {
        Map<String, Object> out = PayloadMasker.mask(Map.of(
                "employmentId", "018f0000-0000-7000-8000-000000000001",
                "fullName", "Trần Thị B",
                "taxCode", "8001234567",
                "amount", 15000000,
                "lineCount", 3,
                "password", "x",
                "note", "STK 0123456789012, mail b.tran@corp.vn",
                "lines", List.of(Map.of("bankAccount", "999", "net", 1))));
        assertThat(out).containsEntry("employmentId", "018f0000-0000-7000-8000-000000000001")
                .containsEntry("fullName", "***").containsEntry("taxCode", "***").containsEntry("amount", 15000000)
                .containsEntry("lineCount", 3).containsEntry("password", "***")
                .containsEntry("note", "STK ***9012, mail ***@corp.vn");
        assertThat(out.get("lines")).isEqualTo(List.of(Map.of("bankAccount", "***", "net", 1)));
    }
}
