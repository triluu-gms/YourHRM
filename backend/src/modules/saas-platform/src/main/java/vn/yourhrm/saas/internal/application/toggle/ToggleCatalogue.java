package vn.yourhrm.saas.internal.application.toggle;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The calculation toggles, declared in configuration (R2-19: P1 toggles are config / deploy toggles, the feature-flag
 * service BR-SAAS-009 is P2), e.g.
 *
 * <pre>
 * yhrm.saas.toggles.definitions:
 *   pay.pit_2026_brackets:
 *     description-vi: ...
 *     description-en: ...
 *     module: pay
 *     rings: [PILOT]          # on for these rings now
 *     effective-from: 2027-01-01   # on for every tenant from this (announced) date
 *     opt-in: true            # other tenants may switch it on early
 * </pre>
 */
@ConfigurationProperties(prefix = "yhrm.saas.toggles")
public record ToggleCatalogue(Map<String, Definition> definitions) {

    public record Definition(String descriptionVi, String descriptionEn, String module, List<String> rings,
            LocalDate effectiveFrom, boolean optIn) {

        public Definition {
            rings = rings == null ? List.of() : List.copyOf(rings);
        }
    }

    public ToggleCatalogue {
        definitions = definitions == null ? Map.of() : new TreeMap<>(definitions);
    }
}
