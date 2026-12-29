package vn.yourhrm.attendance.internal.infra.roster;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;

/** Protected-worker types as of a day for roster validation (BR-ATT-018), via {@code att.protected_flags}. */
@Component
public class RosterProtectedStore {

    private static final String[] TYPES = {"PREGNANCY", "CHILD_UNDER_12M", "DISABILITY", "MINOR", "ELDERLY_WORKER",
        "HAZARDOUS_JOB"};

    private final AttDb db;

    public RosterProtectedStore(AttDb db) {
        this.db = db;
    }

    public Set<String> protectedTypes(UUID employmentId, LocalDate date) {
        return db.jdbc().sql("""
                        select is_pregnant, has_child_under_12m, is_disabled, is_minor, is_elderly_worker, hazardous_job
                          from att.protected_flags(:e, :d)""")
                .param("e", employmentId).param("d", date)
                .query((rs, n) -> {
                    Set<String> s = new HashSet<>();
                    for (int i = 0; i < TYPES.length; i++) {
                        if (rs.getBoolean(i + 1)) {
                            s.add(TYPES[i]);
                        }
                    }
                    return s;
                })
                .optional().orElse(Set.of());
    }
}
