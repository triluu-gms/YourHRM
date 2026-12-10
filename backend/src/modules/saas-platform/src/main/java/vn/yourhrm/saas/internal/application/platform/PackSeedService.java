package vn.yourhrm.saas.internal.application.platform;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.domain.legal.OverrideLevel;
import vn.yourhrm.saas.internal.domain.legal.OverrideRule;
import vn.yourhrm.saas.internal.domain.legal.ParamDefinition;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.legal.PackAuthoringStore;
import vn.yourhrm.saas.internal.infra.legal.PackAuthoringStore.PackRow;
import vn.yourhrm.saas.internal.infra.legal.PackAuthoringStore.ValueRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Initial-pack load (US-SAAS-036): a seed file (bundled under {@code legal-packs/<name>.json}, or uploaded) with key
 * definitions and dated values is loaded INTO a DRAFT pack created through the normal authoring flow. Missing keys are
 * defined; a key already defined with another type is reported, never redefined; a value whose key already has an
 * overlapping value in the draft is skipped (a reload is idempotent). The draft then follows P10 unchanged: IN_TEST with
 * the golden suite run, APPROVED by the consultant (sign-off, four eyes), PUBLISHED. Every bundled value is
 * {@code [verify-legal]}.
 */
@Service
public class PackSeedService {

    private static final Pattern NAME = Pattern.compile("^[a-z0-9-]{1,64}$");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    public record Seed(String code, String title, List<PackAuthoringService.NewDefinition> definitions,
            List<PackAuthoringService.NewValue> values) {
    }

    public record LoadReport(UUID packId, String seed, List<String> definedKeys, List<String> existingKeys,
            List<String> conflictingKeys, int valuesAdded, List<String> skippedValues) {
    }

    private final PackAuthoringStore store;

    public PackSeedService(PackAuthoringStore store) {
        this.store = store;
    }

    /** A bundled seed by name, e.g. {@code vn-initial-2026}. */
    public Seed bundled(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw ApiException.unprocessable("invalid-seed", "Seed names are lower-case letters, digits and '-'");
        }
        ClassPathResource r = new ClassPathResource("legal-packs/" + name + ".json");
        if (!r.exists()) {
            throw ApiException.notFound("legal pack seed", name);
        }
        try (InputStream in = r.getInputStream()) {
            return JSON.readValue(in, Seed.class);
        } catch (IOException e) {
            throw new IllegalStateException("Seed " + name + " unreadable", e);
        }
    }

    @PlatformTransactional
    public LoadReport load(UUID packId, String seedName, Seed seed) {
        PackRow pack = store.pack(packId, true).orElseThrow(() -> ApiException.notFound("legal pack", packId));
        if (!"DRAFT".equals(pack.status())) {
            throw ApiException.conflict("invalid-status", "Pack " + pack.version() + " is " + pack.status()
                    + "; a seed is loaded into a DRAFT pack");
        }
        if (seed == null || seed.values() == null) {
            throw ApiException.unprocessable("invalid-seed", "The seed has no values");
        }
        Map<String, ParamDefinition> defs = new java.util.HashMap<>(store.definitions());
        List<String> defined = new ArrayList<>();
        List<String> existing = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        for (PackAuthoringService.NewDefinition d : seed.definitions() == null
                ? List.<PackAuthoringService.NewDefinition>of() : seed.definitions()) {
            ParamDefinition have = defs.get(d.key());
            if (have != null) {
                (have.valueType().equals(d.valueType()) ? existing : conflicts).add(d.key());
                continue;
            }
            ParamDefinition def = new ParamDefinition(d.key(), d.domainCode(), d.valueType(), d.scalarType(), d.unit(),
                    d.overrideRule() == null ? OverrideRule.NONE : OverrideRule.valueOf(d.overrideRule()),
                    d.overrideScope() == null ? null : OverrideLevel.valueOf(d.overrideScope()), d.descriptionVi(),
                    d.descriptionEn());
            store.insertDefinition(def);
            defs.put(def.key(), def);
            defined.add(def.key());
        }
        List<ValueRow> current = store.values(packId);
        int added = 0;
        List<String> skipped = new ArrayList<>();
        for (PackAuthoringService.NewValue v : seed.values()) {
            ParamDefinition def = defs.get(v.key());
            if (def == null || conflicts.contains(v.key())) {
                skipped.add(v.key() + " (not defined)");
                continue;
            }
            boolean overlaps = current.stream().anyMatch(c -> c.key().equals(v.key())
                    && (c.validTo() == null || v.validFrom().isBefore(c.validTo()))
                    && (v.validTo() == null || c.validFrom().isBefore(v.validTo())));
            if (overlaps) {
                skipped.add(v.key() + " (already in the draft)");
                continue;
            }
            Map<String, Object> rows = v.rows() == null ? Map.of() : v.rows();
            Object value = PackAuthoringService.value(def, v.value(), rows);
            store.insertValue(packId, def.key(), v.validFrom(), v.validTo(), value, v.legalRef(), v.note(), rows);
            added++;
        }
        return new LoadReport(packId, seedName, defined, existing, conflicts, added, skipped);
    }
}
