package vn.yourhrm.people.internal.application.preboarding;

import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.HireCancelled;
import vn.yourhrm.people.internal.application.lifecycle.LifecycleHook;

/**
 * Prepares the pre-hire portal of a direct NEW / REHIRE hire once it is approved before its start date, and closes it
 * when the hire is cancelled (BR-PPL-061). Concurrent hires and transfers are existing employees: no portal. Hires from
 * Recruitment are skipped by {@link PreHireService#prepare}.
 */
@Component
class PreboardingHook implements LifecycleHook {

    private static final Set<String> HIRE_TYPES = Set.of("NEW", "REHIRE");

    private final PreHireService preboarding;

    PreboardingHook(PreHireService preboarding) {
        this.preboarding = preboarding;
    }

    @Override
    public void hired(EmployeeHired e) {
        if (e.hireType() == null || HIRE_TYPES.contains(e.hireType())) {
            preboarding.prepare(e.employmentId(), true);
        }
    }

    @Override
    public void hireCancelled(HireCancelled e) {
        preboarding.cancelFor(e.employmentId(), "Hire cancelled (" + e.cancelKind() + ")");
    }
}
