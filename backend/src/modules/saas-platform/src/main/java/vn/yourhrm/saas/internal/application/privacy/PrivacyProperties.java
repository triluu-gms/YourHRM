package vn.yourhrm.saas.internal.application.privacy;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Vendor-side facts of the privacy registers ({@code yhrm.saas.privacy.*}): the processors and sub-processors with
 * their hosting location (BR-SAAS-024 data residency evidence on the inventory, US-SAAS-038), the security measures
 * and the reference of the vendor's own DPIA as processor (BR-SAAS-083), quoted in every tenant's DPIA template. The
 * defaults describe the Phase-1 deployment; operations overrides them per environment.
 */
@Component
@ConfigurationProperties(prefix = "yhrm.saas.privacy")
public class PrivacyProperties {

    public static class Processor {
        private String name;
        private String role;
        private String service;
        private String location;

        public Processor() {
        }

        public Processor(String name, String role, String service, String location) {
            this.name = name;
            this.role = role;
            this.service = service;
            this.location = location;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }

        public String getService() {
            return service;
        }

        public void setService(String service) {
            this.service = service;
        }

        public String getLocation() {
            return location;
        }

        public void setLocation(String location) {
            this.location = location;
        }
    }

    private List<Processor> processors = new ArrayList<>(List.of(
            new Processor("YourHRM (vendor)", "PROCESSOR", "HRM SaaS platform, application and database hosting",
                    "VN"),
            new Processor("VN cloud provider (IaaS)", "SUB_PROCESSOR",
                    "Compute, PostgreSQL, object storage, KMS, backups", "VN")));
    private List<String> securityMeasures = new ArrayList<>(List.of(
            "Tenant isolation by PostgreSQL row-level security on every tenant table (ADR-0020)",
            "Envelope encryption of sensitive (P3) data with a key per data subject; crypto-shredding on erasure (ADR-0026)",
            "Role-based access with data scopes and field masking; privileged permissions audited (Core RBAC)",
            "Tamper-evident hash-chained audit log, never purged (ADR-0027)",
            "Operators have no default access; time-boxed support grants approved by the tenant (BR-SAAS-033/034)",
            "Data hosted in Viet Nam only (BR-SAAS-024)",
            "TLS in transit, KMS-encrypted storage at rest"));
    private String hostingLocation = "VN";
    private String vendorDpiaReference = "Vendor DPIA (processor) - kept by the vendor security officer [verify-legal]";

    public List<Processor> getProcessors() {
        return processors;
    }

    public void setProcessors(List<Processor> processors) {
        this.processors = processors;
    }

    public List<String> getSecurityMeasures() {
        return securityMeasures;
    }

    public void setSecurityMeasures(List<String> securityMeasures) {
        this.securityMeasures = securityMeasures;
    }

    public String getHostingLocation() {
        return hostingLocation;
    }

    public void setHostingLocation(String hostingLocation) {
        this.hostingLocation = hostingLocation;
    }

    public String getVendorDpiaReference() {
        return vendorDpiaReference;
    }

    public void setVendorDpiaReference(String vendorDpiaReference) {
        this.vendorDpiaReference = vendorDpiaReference;
    }
}
