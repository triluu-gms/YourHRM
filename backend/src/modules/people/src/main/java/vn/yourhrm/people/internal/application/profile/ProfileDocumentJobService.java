package vn.yourhrm.people.internal.application.profile;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.ProfileDocumentJobs;

/**
 * The daily steps of the phase-2 profile and document streams (Dev2 ppl-p2). Each step runs on its own: a failing
 * step is reported and the others still run. Steps of other streams register as {@link DailyStep} beans.
 */
@Service
public class ProfileDocumentJobService implements ProfileDocumentJobs {

    private static final Logger log = LoggerFactory.getLogger(ProfileDocumentJobService.class);

    /** A step of the daily run contributed by a phase-2 stream (e-signature refresh, retention ...). */
    public interface DailyStep {

        String name();

        Object run(LocalDate today);
    }

    private final CertificateService certificates;
    private final List<DailyStep> steps;

    public ProfileDocumentJobService(CertificateService certificates, List<DailyStep> steps) {
        this.certificates = certificates;
        this.steps = steps;
    }

    @Override
    public Map<String, Object> runDaily(LocalDate today) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("certificates", step(() -> certificateExpiryAlerts(today)));
        for (DailyStep s : steps) {
            out.put(s.name(), step(() -> s.run(today)));
        }
        return out;
    }

    @Override
    public int certificateExpiryAlerts(LocalDate today) {
        return certificates.expiryJob(today);
    }

    private static Object step(Supplier<Object> work) {
        try {
            return work.get();
        } catch (RuntimeException e) {
            log.error("People phase-2 daily step failed: {}", e.toString());
            return "FAILED: " + e.getMessage();
        }
    }
}
