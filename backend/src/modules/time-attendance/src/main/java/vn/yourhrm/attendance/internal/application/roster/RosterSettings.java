package vn.yourhrm.attendance.internal.application.roster;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.core.api.Settings;

/**
 * Tenant settings of roster validation (BR-ATT-018), per legal entity and effective-dated.
 */
@Component
public class RosterSettings implements SettingCatalogue {

    // Dev1 ta-p2-r2 ---------------------------------------------------------------------------------------------
    /**
     * D-ta-dev1-08 {@code [verify-legal]}: the legal entity counts normal working hours per week (BLLĐ 2019
     * Art. 105(2)): at most 10 h a day and 48 h a week. On: more than 8 h up to 10 h a day is no warning (above 10 h
     * stays blocking). Off (default): above 8 h a warning, above 10 h blocking.
     */
    public static final String SETTING_WEEKLY_HOURS_REGIME = "att.weekly_hours_regime";
    // end Dev1 ta-p2-r2 -----------------------------------------------------------------------------------------

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<SettingDefinition> settings() {
        Set<String> levels = Set.of("TENANT", "LEGAL_ENTITY");
        return List.of(
                // Dev1 ta-p2-r2
                new SettingDefinition(SETTING_WEEKLY_HOURS_REGIME, "BOOL", List.of(), false, levels, true, false,
                        "Pháp nhân quy định giờ làm việc bình thường theo tuần (tối đa 10 giờ/ngày, 48 giờ/tuần)",
                        "The legal entity counts normal working hours per week (at most 10 h a day, 48 h a week)"));
    }

    /** Is the weekly hours regime on for the legal entity on {@code asOf}? */
    static boolean weeklyHoursRegime(Settings settings, UUID legalEntityId, LocalDate asOf) {
        return settings.booleanValue(SETTING_WEEKLY_HOURS_REGIME, new Settings.Scope(legalEntityId, null), asOf);
    }
}
