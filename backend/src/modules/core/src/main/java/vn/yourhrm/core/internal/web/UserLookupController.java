package vn.yourhrm.core.internal.web;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.UserDirectory;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * CORE-P2-41: user lookup for pickers (delegate, reassign …) available to every signed-in user of the tenant, unlike
 * {@code GET /users} which needs {@code core.user.view}. Active users only, minimal fields (no login, e-mail or
 * other personal data beyond the display name, D7).
 */
@RestController
@RequestMapping("/api/v1/core/users")
class UserLookupController {

    private final UserDirectory directory;

    UserLookupController(UserDirectory directory) {
        this.directory = directory;
    }

    /** One user found: display name plus the job title and org unit of their employment today, if known. */
    record UserLookupItem(UUID userId, String displayName, String jobTitleName, String orgUnitName) {
    }

    @GetMapping("/lookup")
    @PublicEndpoint(reason = "Any signed-in user may pick a colleague (delegate, forward);"
            + " only active users of the tenant and minimal fields are returned (CORE-P2-41)")
    List<UserLookupItem> lookup(@RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "limit", required = false) Integer limit) {
        // limit: default 20, clamped to 1..50 by the directory
        return directory.search(q, limit == null ? UserDirectory.DEFAULT_LIMIT : limit).stream()
                .map(u -> new UserLookupItem(u.userId(), u.displayName(), u.jobTitleName(), u.orgUnitName()))
                .toList();
    }
}
