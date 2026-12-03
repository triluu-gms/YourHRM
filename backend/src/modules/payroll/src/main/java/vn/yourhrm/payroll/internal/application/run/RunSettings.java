package vn.yourhrm.payroll.internal.application.run;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.internal.domain.run.RunChecks;

/**
 * Settings of the run exception report registered with Core (BR-PAY-074, US-PAY-031, decision P11-06): the level of
 * each check ({@code pay.run_exception_levels}, e.g. {@code {"BANK_MISSING": "BLOCK", "NET_ZERO": "OFF"}}) and the
 * thresholds ({@code pay.run_exception_thresholds}: {@code netFloorPct}, {@code variancePct}). Per legal entity.
 */
@Component
class RunSettings implements SettingCatalogue {

    static final String LEVELS = "pay.run_exception_levels";
    static final String THRESHOLDS = "pay.run_exception_thresholds";

    private final ObjectProvider<Settings> settings;

    RunSettings(ObjectProvider<Settings> settings) {
        this.settings = settings;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(new SettingDefinition(LEVELS, "JSON", List.of(), Map.of(), Set.of("TENANT", "LEGAL_ENTITY"),
                        false, false,
                        "Mức xử lý từng loại ngoại lệ của bảng lương (BLOCK, WARN, OFF), ví dụ {\"BANK_MISSING\": \"BLOCK\"}",
                        "Level of each payroll run exception (BLOCK, WARN, OFF), e.g. {\"BANK_MISSING\": \"BLOCK\"}"),
                new SettingDefinition(THRESHOLDS, "JSON", List.of(),
                        Map.of("netFloorPct", 0, "variancePct", 30), Set.of("TENANT", "LEGAL_ENTITY"), false, false,
                        "Ngưỡng kiểm tra bảng lương: lương thực nhận tối thiểu (% tổng thu nhập) và biến động so với"
                                + " kỳ trước (%)",
                        "Payroll run check thresholds: minimum net (% of gross) and variance from the last run (%)"));
    }

    Map<String, String> levels(UUID legalEntityId, LocalDate asOf) {
        Map<String, String> out = new HashMap<>();
        if (value(LEVELS, legalEntityId, asOf) instanceof Map<?, ?> m) {
            m.forEach((k, v) -> {
                if (k != null && v != null) {
                    out.put(k.toString(), v.toString().toUpperCase(java.util.Locale.ROOT));
                }
            });
        }
        return out;
    }

    RunChecks.Thresholds thresholds(UUID legalEntityId, LocalDate asOf) {
        RunChecks.Thresholds d = RunChecks.Thresholds.DEFAULT;
        if (value(THRESHOLDS, legalEntityId, asOf) instanceof Map<?, ?> m) {
            return new RunChecks.Thresholds(decimal(m.get("netFloorPct"), d.netFloorPct()),
                    decimal(m.get("variancePct"), d.variancePct()));
        }
        return d;
    }

    private Object value(String key, UUID legalEntityId, LocalDate asOf) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return null;
        }
        try {
            return s.value(key, new Settings.Scope(legalEntityId, null), asOf);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static BigDecimal decimal(Object v, BigDecimal fallback) {
        if (v instanceof BigDecimal b) {
            return b;
        }
        if (v instanceof Number || v instanceof String) {
            try {
                return new BigDecimal(v.toString());
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
        return fallback;
    }
}
