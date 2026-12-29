package vn.yourhrm.people.internal.application.lifecycle;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.LifecycleJobs;

/**
 * The daily steps of the lifecycle and discipline streams (Dev3 ppl-p2), in order: checklist reminders,
 * post-separation reminders, pre-hire invitation expiry, end of work suspensions, discipline expungement. Each step
 * runs on its own; a failing step never stops the others.
 */
@Service
class LifecycleDailyJobs implements LifecycleJobs {

    private static final Logger log = LoggerFactory.getLogger(LifecycleDailyJobs.class);

    private final List<LifecycleStep> steps;

    LifecycleDailyJobs(List<LifecycleStep> steps) {
        this.steps = steps.stream().sorted(java.util.Comparator.comparingInt(LifecycleStep::order)).toList();
    }

    @Override
    public Map<String, Object> runDaily(LocalDate today) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (LifecycleStep s : steps) {
            try {
                out.put(s.name(), s.run(today));
            } catch (RuntimeException e) {
                log.error("People lifecycle step {} failed: {}", s.name(), e.toString());
                out.put(s.name(), "FAILED: " + e.getMessage());
            }
        }
        return out;
    }
}
