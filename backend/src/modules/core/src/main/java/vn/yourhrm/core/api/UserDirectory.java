package vn.yourhrm.core.api;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Minimal user directory for pickers (CORE-P2-41; e.g. People's MSS delegate picker, BR-PPL-122 / BR-CORE-055): the
 * tenant's user accounts by display name, with the job title and org unit of the user's employment today (from
 * People's {@link EmploymentPlacements}, when People provides it). Evaluated in the current {@code TenantContext}
 * without a permission check: any authenticated user of the tenant may look colleagues up (REST
 * {@code GET /api/v1/core/users/lookup}).
 *
 * <p>Data minimisation (D7, PDPL): only the user id, display name, job title name and org unit name are returned;
 * never the login, e-mail, mobile, employment or person id. Users without a display name are not listed.
 */
public interface UserDirectory {

    int DEFAULT_LIMIT = 20;
    int MAX_LIMIT = 50;
    /** Shorter queries (after trimming) return nothing: no browsing of the whole directory. */
    int MIN_QUERY_LENGTH = 2;

    /**
     * @param jobTitleName name of the job title of the user's employment today, null when unknown
     * @param orgUnitName  name of the org unit of the user's employment today, null when unknown
     * @param active       the account is ACTIVE (always true in {@link #search})
     */
    record UserSummary(UUID userId, String displayName, String jobTitleName, String orgUnitName, boolean active) {
    }

    /**
     * ACTIVE users whose display name contains {@code query}, case- and diacritics-insensitive ("nguyen van a" finds
     * "Nguyễn Văn A", NFR-CORE-011); names starting with the query first, then by name. {@code limit} is clamped to
     * 1..{@link #MAX_LIMIT} ({@link #DEFAULT_LIMIT} when not positive). A query shorter than
     * {@link #MIN_QUERY_LENGTH} characters returns an empty list.
     */
    List<UserSummary> search(String query, int limit);

    /** Labels of known users (any status, see {@link UserSummary#active()}), e.g. to show a chosen delegate. */
    Map<UUID, UserSummary> find(Collection<UUID> userIds);
}
