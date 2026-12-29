package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.Map;

/**
 * Daily work of the lifecycle and discipline streams (Dev3 ppl-p2), run by People's daily job per tenant: checklist
 * and post-separation reminders (BR-PPL-063/076), pre-hire invitation expiry (BR-PPL-061), the end of work
 * suspensions (BR-PPL-082) and the automatic expungement of discipline (BR-PPL-084). Idempotent per tenant and day.
 */
public interface LifecycleJobs {

    /** @return counts per step, for the job log */
    Map<String, Object> runDaily(LocalDate today);
}
