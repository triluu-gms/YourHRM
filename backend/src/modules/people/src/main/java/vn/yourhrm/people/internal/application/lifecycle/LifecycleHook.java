package vn.yourhrm.people.internal.application.lifecycle;

import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.HireCancelled;

/**
 * Extension point of the hire hooks of {@code LifecycleListeners} (e.g. the pre-hire portal, BR-PPL-061). Each call runs
 * in its own People transaction after the hire event committed; a failure is logged only.
 */
public interface LifecycleHook {

    default void hired(EmployeeHired e) {
    }

    default void hireCancelled(HireCancelled e) {
    }
}
