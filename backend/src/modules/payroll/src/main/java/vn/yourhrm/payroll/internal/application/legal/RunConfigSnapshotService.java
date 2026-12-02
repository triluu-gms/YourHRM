package vn.yourhrm.payroll.internal.application.legal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.application.component.ConfigSnapshotService;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.payroll.internal.domain.component.ConfigSnapshot;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.legal.LegalValueSet;
import vn.yourhrm.payroll.internal.domain.legal.LegalValueSet.Read;
import vn.yourhrm.payroll.internal.domain.legal.LegalValueSet.Resolved;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.legal.RunConfigSnapshotStore;
import vn.yourhrm.payroll.internal.infra.legal.RunConfigSnapshotStore.Inserted;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.legal.LegalParameters.Value;

/**
 * Legal parameters read from the Legal Parameter Service by effective date and sealed per run (BR-PAY-010, US-PAY-024,
 * IF-PAY-C-29). Payroll never stores a legal value of its own: the values a configuration uses are read through
 * {@link LegalParameters} ({@code getParam(key, scope, asOfDate)}, scope = the run's legal entity, so legal-entity and
 * tenant overrides apply where the pack allows them) and frozen with the component configuration in one
 * {@code pay.run_config_snapshot} row, stamped with the pack id and version, so every result can be reproduced.
 *
 * <p>Keys: every {@code PARAM(...)} of the published formula versions in force in the period and every PIT cap key of
 * the active component versions (BR-PAY-003); {@code extraKeys} are the statutory keys the calculation kernel itself
 * reads (rates, caps, brackets: added by the run stories). A key missing on the first or last day of the period refuses
 * the snapshot (422 {@code legal-parameter-missing}): no constant ever stands in for it.
 *
 * <p>The DDL has no {@code pay.legal_param_set} table (BRD §6 name): the resolved set is the {@code legal} section of
 * the snapshot payload, the stamps are {@code legal_pack_id} / {@code legal_pack_version} / {@code override_version}.
 * {@code override_version} is 0 until the LPS read API exposes the override-set version; per-key override flags are in
 * the payload.
 */
@Service
public class RunConfigSnapshotService {

    public static final String FORMAT = "pay.run-config/1";

    /** The legal values a run of the legal entity and period would be bound to (preview, nothing stored). */
    public record LegalValuesView(UUID legalEntityId, LocalDate from, LocalDate to, UUID packId, long packVersion,
            List<String> keys, List<String> missing, List<String> midPeriodChanges, List<String> overridden,
            Map<String, Object> values) {
    }

    /** A sealed snapshot: the row a payroll run points to ({@code payroll_run.config_snapshot_id}). */
    public record SealedSnapshot(UUID id, String configSha256, UUID legalPackId, long legalPackVersion,
            int overrideVersion, String configVersion, boolean created, int componentVersionCount,
            List<String> legalKeys, List<String> midPeriodChanges) {
    }

    private final LegalParameters legal;
    private final ConfigSnapshotService config;
    private final RunConfigSnapshotStore store;

    public RunConfigSnapshotService(LegalParameters legal, ConfigSnapshotService config,
            RunConfigSnapshotStore store) {
        this.legal = legal;
        this.config = config;
        this.store = store;
    }

    /** What {@link #seal} would freeze for {@code [from, to]} (inclusive), without refusing a missing key. */
    @PayTransactional(readOnly = true)
    public LegalValuesView preview(UUID legalEntityId, LocalDate from, LocalDate to, List<String> extraKeys) {
        EffectivePeriod period = period(legalEntityId, from, to);
        List<String> keys = keys(period, extraKeys);
        LegalValueSet.Built built = resolve(legalEntityId, from, to, keys);
        @SuppressWarnings("unchecked")
        Map<String, Object> values = (Map<String, Object>) built.payload().get("values");
        return new LegalValuesView(legalEntityId, from, to, built.packId(), built.packVersion(), keys,
                built.missing(), built.midPeriodChanges(), built.overridden(), values);
    }

    /**
     * Resolves the component configuration and the legal values of {@code [from, to]} (inclusive) for the legal
     * entity, and stores them as one deduplicated {@code pay.run_config_snapshot} row. Call inside the Payroll
     * transaction of the run (SNAPSHOTTING).
     *
     * @param configVersion human-readable configuration release label stored on the row
     */
    @PayTransactional
    public SealedSnapshot seal(UUID legalEntityId, LocalDate from, LocalDate to, List<String> extraKeys,
            String configVersion) {
        if (configVersion == null || configVersion.isBlank()) {
            throw ApiException.unprocessable("config-version-required", "The configuration version label is"
                    + " required");
        }
        EffectivePeriod period = period(legalEntityId, from, to);
        List<String> keys = keys(period, extraKeys);
        LegalValueSet.Built legalSet = resolve(legalEntityId, from, to, keys);
        if (!legalSet.missing().isEmpty()) {
            throw ApiException.unprocessable("legal-parameter-missing", "The Legal Parameter Service does not define "
                    + String.join(", ", legalSet.missing()) + " for the whole period " + from + " - " + to,
                    Map.of("keys", legalSet.missing()));
        }
        if (legalSet.packId() == null) {
            throw ApiException.unprocessable("legal-pack-unresolved", "No legal parameter is referenced, so no legal"
                    + " pack can be stamped on the snapshot");
        }
        ConfigSnapshot.Built components = config.resolve(period);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("format", FORMAT);
        payload.put("config", components.payload());
        payload.put("legal", legalSet.payload());
        Object canonical = CanonicalJson.normalise(payload);
        String json = CanonicalJson.write(canonical);
        String sha = CanonicalJson.sha256Hex(json);
        Inserted row = store.insert(sha, legalSet.packId(), legalSet.packVersion(), 0, configVersion.strip(), json);
        return new SealedSnapshot(row.row().id(), sha, row.row().legalPackId(), row.row().legalPackVersion(),
                row.row().overrideVersion(), row.row().configVersion(), row.created(), components.versionCount(),
                keys, legalSet.midPeriodChanges());
    }

    private List<String> keys(EffectivePeriod period, List<String> extraKeys) {
        java.util.SortedSet<String> keys = new java.util.TreeSet<>(store.referencedParamKeys(period));
        if (extraKeys != null) {
            extraKeys.stream().filter(k -> k != null && !k.isBlank()).map(String::strip).forEach(keys::add);
        }
        return new ArrayList<>(keys);
    }

    private LegalValueSet.Built resolve(UUID legalEntityId, LocalDate from, LocalDate to, List<String> keys) {
        Scope scope = new Scope(legalEntityId, null);
        List<Read> reads = keys.stream()
                .map(k -> new Read(k, resolved(legal.value(k, scope, from)), resolved(legal.value(k, scope, to))))
                .toList();
        try {
            return LegalValueSet.build(legalEntityId, from, to, reads);
        } catch (IllegalStateException e) {
            throw ApiException.conflict("legal-pack-mismatch", e.getMessage());
        }
    }

    private static Resolved resolved(Optional<Value> v) {
        return v.map(x -> new Resolved(x.value(), x.packId(), x.packVersion(), x.overridden())).orElse(null);
    }

    private static EffectivePeriod period(UUID legalEntityId, LocalDate from, LocalDate to) {
        if (legalEntityId == null) {
            throw ApiException.unprocessable("legal-entity-required", "The legal entity is required");
        }
        if (from == null || to == null || to.isBefore(from)) {
            throw ApiException.unprocessable("invalid-period", "The period is from <= to (both inclusive)");
        }
        return EffectivePeriod.ofInclusive(from, to);
    }
}
