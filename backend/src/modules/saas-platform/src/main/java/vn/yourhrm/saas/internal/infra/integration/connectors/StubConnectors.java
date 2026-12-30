package vn.yourhrm.saas.internal.infra.integration.connectors;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Field;

/**
 * The connector stubs of Phase 2 (BR-SAAS-068; live connectors BR-SAAS-059/060/061/063 need vendor certification):
 * MISA AMIS accounting, bank host-to-host payments, VSS I-VAN declarations and an e-signature provider. A stub checks
 * the required settings and credentials and answers a simulated reference without any network call; input
 * {@code "simulate": "FAIL"} answers a failure (sandbox rehearsal of the retry and alert path). Replacing a stub by a
 * live connector keeps the hub, the connection and its credentials. Never under a production profile (SAAS-P2C-09,
 * {@code SimulatedAdapterGuard}): {@code yhrm.saas.integration.stub-connectors=false} switches them off.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "yhrm.saas.integration.stub-connectors", havingValue = "true", matchIfMissing = true)
class StubConnectors {

    @Bean
    IntegrationConnector misaAmisConnector() {
        return new Stub(new IntegrationConnector.Descriptor("misa-amis", "ACCOUNTING", "MISA AMIS Kế toán",
                "MISA AMIS Accounting", "MISA", true,
                List.of(new Field("companyCode", "Mã công ty trên AMIS", "AMIS company code", true)),
                List.of(new Field("appId", "App ID", "App ID", true),
                        new Field("accessCode", "Mã truy cập", "Access code", true)),
                List.of("push_gl_journal"), IntegrationConnector.RESIDENCY_VN, List.of()));
    }

    @Bean
    IntegrationConnector bankHostToHostConnector() {
        return new Stub(new IntegrationConnector.Descriptor("bank-h2h", "BANK", "Chi lương host-to-host ngân hàng",
                "Bank host-to-host payments", "VCB / BIDV / VietinBank / TCB / MB / ACB", true,
                List.of(new Field("bankCode", "Mã ngân hàng", "Bank code", true),
                        new Field("debitAccountRef", "Tài khoản nguồn (mã tham chiếu)", "Debit account reference",
                                true)),
                List.of(new Field("clientId", "Client ID", "Client ID", true),
                        new Field("clientSecret", "Client secret", "Client secret", true),
                        new Field("signingKey", "Khóa ký", "Signing key", false)),
                List.of("submit_payment_batch", "fetch_payment_status"), IntegrationConnector.RESIDENCY_VN, List.of()));
    }

    @Bean
    IntegrationConnector vssIvanConnector() {
        return new Stub(new IntegrationConnector.Descriptor("vss-ivan", "SOCIAL_INSURANCE",
                "Khai báo BHXH qua I-VAN", "VSS declarations through an I-VAN", "I-VAN", true,
                List.of(new Field("siUnitCode", "Mã đơn vị BHXH", "SI unit code", true)),
                List.of(new Field("username", "Tên đăng nhập I-VAN", "I-VAN user name", true),
                        new Field("password", "Mật khẩu I-VAN", "I-VAN password", true)),
                List.of("submit_declaration", "fetch_result"), IntegrationConnector.RESIDENCY_VN, List.of()));
    }

    @Bean
    IntegrationConnector eSignatureConnector() {
        return new Stub(new IntegrationConnector.Descriptor("esign", "E_SIGNATURE", "Ký số hợp đồng điện tử",
                "Electronic contract signature", "eContract provider", true, List.of(),
                List.of(new Field("apiKey", "API key", "API key", true)),
                List.of("send_for_signature", "fetch_signature_status"), IntegrationConnector.RESIDENCY_VN, List.of()));
    }

    /**
     * A provider hosted outside Vietnam (simulated): its connections stay DISABLED until the cross-border transfer
     * assessment is recorded (D-dev4-15).
     */
    @Bean
    IntegrationConnector internationalESignatureConnector() {
        return new Stub(new IntegrationConnector.Descriptor("intl-esign", "E_SIGNATURE",
                "Ký điện tử quốc tế (máy chủ ngoài Việt Nam)", "International e-signature (hosted outside Vietnam)",
                "International provider", true, List.of(), List.of(new Field("apiKey", "API key", "API key", true)),
                List.of("send_for_signature"), IntegrationConnector.RESIDENCY_OUTSIDE_VN, List.of()));
    }

    /** A stub connector: validates, never calls out (no egress host). */
    static final class Stub implements IntegrationConnector {

        private final Descriptor descriptor;

        Stub(Descriptor descriptor) {
            this.descriptor = descriptor;
        }

        @Override
        public Descriptor descriptor() {
            return descriptor;
        }

        @Override
        public Result test(Context context) {
            String missing = missing(context);
            return missing == null ? Result.ok(null, Map.of("stub", true, "reachable", true))
                    : Result.failed("Missing " + missing);
        }

        @Override
        public Result run(Context context, String operation, Map<String, Object> input) {
            String missing = missing(context);
            if (missing != null) {
                return Result.failed("Missing " + missing);
            }
            if ("FAIL".equals(input.get("simulate"))) {
                return Result.failed(descriptor.vendor() + " sandbox rejected the request (simulated)");
            }
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("stub", true);
            response.put("operation", operation);
            response.put("accepted", true);
            response.put("items", input.get("items") instanceof List<?> l ? l.size() : 0);
            return Result.ok(descriptor.code() + "-" + UUID.randomUUID().toString().substring(0, 8), response);
        }

        private String missing(Context c) {
            for (Field f : descriptor.configFields()) {
                Object v = c.config().get(f.name());
                if (f.required() && (v == null || v.toString().isBlank())) {
                    return f.name();
                }
            }
            for (Field f : descriptor.credentialFields()) {
                String v = c.credentials().get(f.name());
                if (f.required() && (v == null || v.isBlank())) {
                    return f.name();
                }
            }
            return null;
        }
    }
}
