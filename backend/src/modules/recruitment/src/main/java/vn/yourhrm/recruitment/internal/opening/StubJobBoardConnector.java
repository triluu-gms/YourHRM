package vn.yourhrm.recruitment.internal.opening;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Dev / test adapter of {@link JobBoardConnector} (no external call): every board "publishes" with a fake external id
 * and URL under {@code https://jobs.example.invalid/}. A title containing {@code [fail]} fails, so the FAILED / retry
 * path can be exercised. Applications to import are queued with {@link #queue}. Active unless
 * {@code yhrm.recruitment.job-boards.adapter} names another adapter.
 */
@Component
@ConditionalOnProperty(name = "yhrm.recruitment.job-boards.adapter", havingValue = "stub", matchIfMissing = true)
public class StubJobBoardConnector implements JobBoardConnector {

    private static final ConcurrentHashMap<String, List<ImportedApplication>> QUEUED = new ConcurrentHashMap<>();

    @Override
    public Set<String> channels() {
        return Set.of("TOPCV", "VIETNAMWORKS", "ITVIEC", "LINKEDIN");
    }

    @Override
    public Result publish(PostingRequest r) {
        if (r.titleVi() != null && r.titleVi().contains("[fail]")) {
            return Result.failed(r.channel() + ": board rejected the posting (stub)");
        }
        String ext = "stub-" + r.channel().toLowerCase(Locale.ROOT) + "-" + r.postingId().toString().substring(24);
        return Result.ok(ext, "https://jobs.example.invalid/" + r.channel().toLowerCase(Locale.ROOT) + "/" + ext);
    }

    @Override
    public Result unpublish(UUID tenantId, String channel, String externalId) {
        return Result.ok(externalId, null);
    }

    @Override
    public List<ImportedApplication> fetchApplications(UUID tenantId, String channel, String externalId,
            Instant since) {
        List<ImportedApplication> q = QUEUED.remove(tenantId + "|" + externalId);
        return q == null ? List.of() : q;
    }

    /** Test / demo hook: applications the next import of the posting will receive. */
    public static void queue(UUID tenantId, String externalId, List<ImportedApplication> applications) {
        QUEUED.put(tenantId + "|" + externalId, List.copyOf(applications));
    }
}
