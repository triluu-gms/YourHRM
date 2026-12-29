package vn.yourhrm.people.internal.application.lifecycle;

import java.time.LocalDate;
import java.util.function.Function;

/** One daily step of the lifecycle and discipline streams ({@code LifecycleDailyJobs}); {@link #order()} sorts them. */
public interface LifecycleStep {

    String name();

    int order();

    /** Runs in the bound tenant; returns a summary for the job log. */
    Object run(LocalDate today);

    static LifecycleStep of(String name, int order, Function<LocalDate, Object> work) {
        return new LifecycleStep() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public int order() {
                return order;
            }

            @Override
            public Object run(LocalDate today) {
                return work.apply(today);
            }
        };
    }
}
