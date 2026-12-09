package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A legal parameter pack was published (P10 step 4, ADR-0010/0025): it is now the current pack for every date, the
 * previous one is SUPERSEDED. Global, not about one tenant ({@code tenantId} null; the outbox row carries the
 * sentinel tenant). Payroll and T&A use it to drop cached parameters and to open retro work for approved periods from
 * {@code effectiveDate} that use one of {@code changedKeys}.
 *
 * @param changedKeys   keys whose values differ from the superseded pack (added, changed or removed), sorted
 * @param effectiveDate earliest {@code valid_from} among the changed values, old and new; null when nothing changed
 */
public record LegalParameterPackPublished(UUID packId, String packCode, long packVersion, UUID supersededPackId,
        Long supersededPackVersion, List<String> changedKeys, LocalDate effectiveDate) implements SaasEvent {

    public static final String TYPE = "saas.LegalParameterPackPublished";

    public LegalParameterPackPublished {
        changedKeys = List.copyOf(changedKeys);
    }

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public UUID tenantId() {
        return null;
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public String aggregateType() {
        return "legal_param_pack";
    }

    @Override
    public UUID aggregateId() {
        return packId;
    }
}
