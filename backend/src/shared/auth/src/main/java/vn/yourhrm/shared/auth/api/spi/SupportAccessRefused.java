package vn.yourhrm.shared.auth.api.spi;

/**
 * Thrown by {@link UserAccountResolver#resolveSupport} when a valid support session asks for something it may never do
 * (D-dev3-07/08: an operator viewing as a user exports data, touches credentials or does an owner-only action). The
 * attempt is logged before it is thrown; {@code TenantContextFilter} answers 403 with {@link #code()}.
 */
public class SupportAccessRefused extends RuntimeException {

    private final String code;

    public SupportAccessRefused(String code, String detail) {
        super(detail);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
