package vn.yourhrm.payroll.internal.application.component;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.domain.component.ConfigSnapshot;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.lookup.LookupRules;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore.VersionRow;
import vn.yourhrm.payroll.internal.infra.component.ConfigUsageStore;
import vn.yourhrm.payroll.internal.infra.lookup.LookupStore;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The compiled configuration a payroll run is bound to (BR-PAY-004/072, US-PAY-011), component part: every
 * component's ACTIVE version(s) in force in a period, as the canonical payload and SHA-256 that
 * {@code pay.run_config_snapshot} stores ({@code payload}, {@code config_sha256}). Rules in {@link ConfigSnapshot}.
 *
 * <p>Built and hashed only, not stored: a {@code run_config_snapshot} row also needs the legal pack stamps
 * ({@code legal_pack_id}, {@code legal_pack_version}, {@code override_version}) and the resolved legal values in its
 * payload (DESIGN §8), which only run orchestration resolves for a run's legal entity and period (US-PAY-029). A
 * component-only row would carry a hash no run ever matches. Run orchestration will add those sections to the payload
 * and insert it with {@code ON CONFLICT (tenant_id, config_sha256) DO NOTHING}.
 */
@Service
public class ConfigSnapshotService {

    /** A built configuration: its hash, the period it was resolved for ({@code [from, to)}) and the payload. */
    public record ConfigSnapshotView(String format, String configSha256, LocalDate from, LocalDate to,
            int componentCount, int versionCount, Map<String, Object> payload) {
    }

    private final ComponentStore store;
    private final ConfigUsageStore usageStore;
    private final LookupStore lookupStore;

    public ConfigSnapshotService(ComponentStore store, ConfigUsageStore usageStore, LookupStore lookupStore) {
        this.store = store;
        this.usageStore = usageStore;
        this.lookupStore = lookupStore;
    }

    /** The configuration for {@code [from, to)}; {@code to} {@code null} means the single day {@code from}. */
    @PayTransactional(readOnly = true)
    public ConfigSnapshotView build(LocalDate from, LocalDate to) {
        if (from == null) {
            throw ApiException.unprocessable("date-required", "The start date (from) is required");
        }
        EffectivePeriod period = to == null ? EffectivePeriod.ofDay(from) : new EffectivePeriod(from, to);
        ConfigSnapshot.Built built = resolve(period);
        return new ConfigSnapshotView(ConfigSnapshot.FORMAT, built.sha256(), period.validFrom(), period.validTo(),
                built.componentCount(), built.versionCount(), built.payload());
    }

    /** Resolves the configuration of {@code period}; call inside a Payroll transaction (run orchestration). */
    public ConfigSnapshot.Built resolve(EffectivePeriod period) {
        List<ConfigSnapshot.Component> components = store.components(null, null).stream()
                .map(c -> new ConfigSnapshot.Component(c.id(), c.data().code(), c.data().nameVi(), c.data().nameEn(),
                        c.data().type(), c.data().contractAllowance(), c.system(), c.status()))
                .toList();
        List<VersionRow> rows = store.activeVersionsOverlapping(period);
        List<ConfigSnapshot.Version> versions = rows.stream()
                .map(v -> new ConfigSnapshot.Version(v.id(), v.componentId(), v.spec())).toList();
        List<UUID> formulaIds = rows.stream().map(v -> v.spec().calc().formulaId()).filter(Objects::nonNull)
                .distinct().toList();
        List<ConfigSnapshot.FormulaVersion> formulas = usageStore.publishedFormulaVersions(formulaIds, period);
        List<String> tableCodes = usageStore.referencedLookupCodes(
                formulas.stream().map(ConfigSnapshot.FormulaVersion::id).toList());
        List<ConfigSnapshot.LookupVersion> lookups = lookupStore.publishedOverlapping(tableCodes, period).stream()
                .map(p -> new ConfigSnapshot.LookupVersion(p.version().id(), p.table().id(), p.table().def().code(),
                        p.table().def().kind().name(),
                        p.table().def().keyTypes().stream().map(Enum::name).toList(),
                        p.table().def().valueType().name(), p.version().versionNo(), p.version().period(),
                        p.version().rowsSha256(), LookupRules.canonical(p.table().def(), p.rows())))
                .toList();
        return ConfigSnapshot.build(period, components, versions, formulas, lookups);
    }
}
