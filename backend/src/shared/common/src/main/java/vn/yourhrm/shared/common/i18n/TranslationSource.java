package vn.yourhrm.shared.common.i18n;

import java.util.List;

/**
 * Backend texts a module (or an engine holding other modules' texts, e.g. Core's notification templates) offers for
 * the vi/en translation review (US-SAAS-056, BR-SAAS-026): SaaS collects every source into per-module bundles for
 * export and checks imported bundles against them.
 */
public interface TranslationSource {

    /**
     * @param module module code the text belongs to (saas, core, hr, att, pay, rec)
     * @param key    stable message key within the module
     */
    record Entry(String module, String key, String vi, String en) {
    }

    List<Entry> entries();
}
