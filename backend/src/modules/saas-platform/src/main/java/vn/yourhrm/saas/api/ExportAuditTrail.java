package vn.yourhrm.saas.api;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * SPI of the tenant audit store for the reporting framework (BR-SAAS-046 / 053 "every export is audited: who, which
 * report, parameters, row count"; US-SAAS-047 / 052). Implemented by Core, the only tenant audit store; SaaS calls it
 * for every report or list export and every download from the output file centre, in the current tenant context
 * (the actor is the current user). Details hold codes, ids and counts only, never P2 / P3 values (D7).
 */
public interface ExportAuditTrail {

    void record(Entry entry);

    /**
     * @param action        {@code EXPORT} (report / list file) or {@code DOWNLOAD} (output file centre)
     * @param module        owner module of the data: saas, core, hr, att, pay or rec
     * @param objectType    {@code report} or the output file kind's object, e.g. {@code bank_payment_file}
     * @param objectId      the file's id in its owner module (null for a report)
     * @param personalData  the file may carry personal data: recorded as a personal-data export (BR-CORE-091)
     */
    record Entry(String action, String module, String objectType, UUID objectId, UUID legalEntityId,
            boolean personalData, Map<String, String> details) {

        public Entry {
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(module, "module");
            Objects.requireNonNull(objectType, "objectType");
            details = details == null ? Map.of() : Map.copyOf(details);
        }
    }
}
