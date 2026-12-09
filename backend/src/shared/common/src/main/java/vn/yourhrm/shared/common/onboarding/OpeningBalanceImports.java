package vn.yourhrm.shared.common.onboarding;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * SPI of the go-live onboarding (BR-SAAS-069..072, US-SAAS-059/061/065), implemented by Core's import engine: the
 * registered import types, the opening-balance jobs of a legal entity with their reconciliation lines, and the legal
 * entity facts the cut-over plan needs. SaaS reads Core only through this interface (it never imports Core). Every
 * method runs in the caller's {@code TenantContext} without a user permission check (system-to-system): the SaaS
 * endpoints check {@code saas.golive.*} first. No row data and no P3 value crosses it; amounts are reconciliation
 * aggregates (P2).
 */
public interface OpeningBalanceImports {

    /** A registered import type (BR-CORE-110); {@code controlChecks} are its reconciliation check codes. */
    record ImportTypeInfo(String code, String ownerModule, String nameVi, String nameEn, String templateVersion,
            boolean openingBalance, List<String> dependsOn, List<String> controlChecks) {

        public ImportTypeInfo {
            dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
            controlChecks = controlChecks == null ? List.of() : List.copyOf(controlChecks);
        }
    }

    /**
     * An import job of a legal entity (or tenant-wide: {@code legalEntityId} null).
     *
     * @param unmappedColumns columns of the file the template does not know and nobody mapped yet (US-SAAS-062)
     */
    record JobInfo(UUID jobId, String importType, String mode, String status, UUID legalEntityId, LocalDate asOfDate,
            int rowCount, int errorCount, int warningCount, int unmappedColumns, int mismatches, int waivers,
            Instant createdAt, Instant signedOffAt, Instant committedAt) {
    }

    /** One line of {@code core.import_reconciliation}. */
    record ReconciliationLine(UUID jobId, String importType, String checkCode, String grainKey,
            BigDecimal controlValue, BigDecimal stagedValue, BigDecimal committedValue, BigDecimal tolerance,
            String status, String waiverReason) {
    }

    List<ImportTypeInfo> types();

    /** Jobs of the legal entity and tenant-wide jobs, newest first (cancelled and failed ones included). */
    List<JobInfo> jobs(UUID legalEntityId);

    /** Reconciliation lines of the given jobs. */
    List<ReconciliationLine> reconciliation(List<UUID> jobIds);

    /** The legal entity's code, empty when the tenant has no such legal entity. */
    Optional<String> legalEntityCode(UUID legalEntityId);

    /** The legal entity has at least one org unit (the "org" step of the load order may be met without an import). */
    boolean hasOrgUnits(UUID legalEntityId);
}
