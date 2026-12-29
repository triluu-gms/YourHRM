package vn.yourhrm.saas.internal.web.integration;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.regex.Pattern;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Reads the standard {@code Idempotency-Key} request header of a public API write (ADR-0014 §3, D-dev4-14). The key
 * is stored per (tenant from the validated credential, API client, key), so the header never decides the tenant;
 * this class is therefore exempted by name from the ArchUnit rule {@code tenantIsNeverReadFromRequestHeaders}
 * (ADR-0003 forbids taking the tenant from a header, not every header).
 */
final class IdempotencyKeyResolver {

    static final String HEADER = "Idempotency-Key";
    private static final Pattern FORMAT = Pattern.compile("^[A-Za-z0-9._:-]{8,128}$");

    private IdempotencyKeyResolver() {
    }

    /** The key; 422 {@code idempotency-key-required} when it is missing or malformed. */
    static String require(HttpServletRequest request) {
        return Optional.ofNullable(request.getHeader(HEADER)).filter(k -> FORMAT.matcher(k).matches())
                .orElseThrow(() -> ApiException.unprocessable("idempotency-key-required",
                        "An Idempotency-Key header of 8..128 characters [A-Za-z0-9._:-] is required"));
    }
}
