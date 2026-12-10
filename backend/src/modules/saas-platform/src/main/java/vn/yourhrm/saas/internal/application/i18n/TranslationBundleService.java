package vn.yourhrm.saas.internal.application.i18n;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.i18n.TranslationStore;
import vn.yourhrm.saas.internal.infra.i18n.TranslationStore.Reviewed;
import vn.yourhrm.shared.auth.api.PermissionCatalogue;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.i18n.TranslationSource;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Translation bundles per module for the external vi/en review (US-SAAS-056, BR-SAAS-026, NFR-SAAS-013). Export: every
 * backend text of a module (permission names of the module's catalogue, notification and system e-mail templates from
 * every {@link TranslationSource}), with the reviewed text where one was imported. Import: a reviewed bundle of the
 * same module; every key must exist, both languages must be filled and keep the source's placeholders
 * ({@code {{name}}} / {@code {name}}); otherwise nothing is stored. Reviewed texts are kept in
 * {@code saas.translation_entry} for the developers to fold into the code bundles (the SPA's own ICU bundles stay
 * in {@code frontend/}).
 */
@Service
public class TranslationBundleService {

    public static final Set<String> MODULES = Set.of("saas", "core", "hr", "att", "pay", "rec");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{?\\s*([A-Za-z0-9_.]+)\\s*}}?");

    /** @param reviewed true when vi / en are the imported reviewed texts */
    public record BundleEntry(String key, String vi, String en, String sourceVi, String sourceEn, boolean reviewed) {
    }

    public record Bundle(String module, List<BundleEntry> entries) {
    }

    public record ImportEntry(String key, String vi, String en) {
    }

    public record ImportRequest(String importRef, List<ImportEntry> entries) {
    }

    public record ImportReport(String module, int stored, Map<String, String> errors) {
    }

    private final ObjectProvider<PermissionCatalogue> permissions;
    private final ObjectProvider<TranslationSource> sources;
    private final TranslationStore store;
    private final PlatformAudit audit;

    public TranslationBundleService(ObjectProvider<PermissionCatalogue> permissions,
            ObjectProvider<TranslationSource> sources, TranslationStore store, PlatformAudit audit) {
        this.permissions = permissions;
        this.sources = sources;
        this.store = store;
        this.audit = audit;
    }

    /** The module's source texts: key → [vi, en]. */
    Map<String, String[]> source(String module) {
        Map<String, String[]> out = new TreeMap<>();
        permissions.orderedStream().filter(c -> module.equals(c.module()))
                .forEach(c -> c.permissions().forEach(p -> out.put("permission." + p.code(),
                        new String[] {p.nameVi(), p.nameEn()})));
        sources.orderedStream().forEach(s -> s.entries().stream().filter(e -> module.equals(e.module()))
                .forEach(e -> out.put(e.key(), new String[] {e.vi(), e.en()})));
        if ("saas".equals(module) && out.keySet().stream().noneMatch(k -> k.startsWith("notification."))) {
            for (TenantNotices.Template t : TenantNotices.TEMPLATES) {     // without Core (module tests)
                out.put("notification." + t.eventCode() + ".IN_APP.subject", new String[] {t.subjectVi(), t.subjectEn()});
                out.put("notification." + t.eventCode() + ".IN_APP.body", new String[] {t.bodyVi(), t.bodyEn()});
            }
        }
        return out;
    }

    @PlatformTransactional(readOnly = true)
    public Bundle export(String module) {
        check(module);
        Map<String, Reviewed> reviewed = new LinkedHashMap<>();
        store.of(module).forEach(r -> reviewed.put(r.key(), r));
        List<BundleEntry> out = new ArrayList<>();
        source(module).forEach((k, v) -> {
            Reviewed r = reviewed.get(k);
            out.add(new BundleEntry(k, r == null ? v[0] : r.vi(), r == null ? v[1] : r.en(), v[0], v[1], r != null));
        });
        return new Bundle(module, out);
    }

    @PlatformTransactional
    public ImportReport importBundle(String module, ImportRequest req) {
        check(module);
        if (req == null || req.entries() == null || req.entries().isEmpty() || req.importRef() == null
                || req.importRef().isBlank()) {
            throw ApiException.unprocessable("invalid-bundle", "importRef and at least one entry are required");
        }
        Map<String, String[]> src = source(module);
        Map<String, String> errors = new TreeMap<>();
        for (ImportEntry e : req.entries()) {
            String[] s = e.key() == null ? null : src.get(e.key());
            if (s == null) {
                errors.put(String.valueOf(e.key()), "unknown key");
            } else if (blank(e.vi()) || blank(e.en())) {
                errors.put(e.key(), "both vi and en are required");
            } else {
                Set<String> wanted = placeholders(s[0] == null ? s[1] : s[0]);
                if (!placeholders(e.vi()).equals(wanted) || !placeholders(e.en()).equals(wanted)) {
                    errors.put(e.key(), "placeholders must stay " + wanted);
                }
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable("invalid-bundle", errors.size() + " entries are invalid",
                    Map.of("errors", errors));
        }
        for (ImportEntry e : req.entries()) {
            store.upsert(module, e.key(), e.vi().strip(), e.en().strip(), PlatformContext.operatorId(),
                    req.importRef().strip());
        }
        audit.append(null, "i18n.BundleImported", Map.of("module", module, "entries", req.entries().size(),
                "importRef", req.importRef().strip()));
        return new ImportReport(module, req.entries().size(), Map.of());
    }

    static Set<String> placeholders(String text) {
        Set<String> out = new TreeSet<>();
        if (text != null) {
            Matcher m = PLACEHOLDER.matcher(text);
            while (m.find()) {
                out.add(m.group(1));
            }
        }
        return out;
    }

    private static void check(String module) {
        if (module == null || !MODULES.contains(module)) {
            throw ApiException.notFound("module", module);
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
