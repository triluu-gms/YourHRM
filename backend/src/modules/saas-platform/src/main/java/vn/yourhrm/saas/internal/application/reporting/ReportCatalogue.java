package vn.yourhrm.saas.internal.application.reporting;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.api.ReportDefinition;
import vn.yourhrm.saas.api.ReportProvider;

/**
 * The single report catalogue (BR-SAAS-046, US-SAAS-046): every {@link ReportProvider} bean of every module, read at
 * first use (so module beans are complete). A definition must belong to its provider's module and its code must be
 * unique across modules; a wrong registration fails loudly instead of silently shadowing another report.
 */
@Component
class ReportCatalogue {

    static final Set<String> MODULES = Set.of("core", "hr", "att", "pay", "rec", "saas");

    record Entry(ReportDefinition definition, ReportProvider provider) {
    }

    private final ObjectProvider<ReportProvider> providers;
    private volatile Map<String, Entry> entries;

    ReportCatalogue(ObjectProvider<ReportProvider> providers) {
        this.providers = providers;
    }

    Collection<Entry> all() {
        return entries().values();
    }

    Optional<Entry> find(String code) {
        return Optional.ofNullable(entries().get(code));
    }

    private Map<String, Entry> entries() {
        Map<String, Entry> e = entries;
        if (e == null) {
            synchronized (this) {
                if (entries == null) {
                    entries = load();
                }
                e = entries;
            }
        }
        return e;
    }

    private Map<String, Entry> load() {
        Map<String, Entry> out = new LinkedHashMap<>();
        providers.orderedStream().forEach(p -> {
            if (!MODULES.contains(p.module())) {
                throw new IllegalStateException("Report provider " + p.getClass().getName() + " has unknown module "
                        + p.module());
            }
            for (ReportDefinition d : p.reports()) {
                if (!d.module().equals(p.module())) {
                    throw new IllegalStateException("Report " + d.code() + " is registered by module " + p.module());
                }
                if (out.putIfAbsent(d.code(), new Entry(d, p)) != null) {
                    throw new IllegalStateException("Report code " + d.code() + " is registered twice");
                }
            }
        });
        return java.util.Collections.unmodifiableMap(out);
    }
}
