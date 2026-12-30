package vn.yourhrm.saas.internal.application.billing;

/**
 * Minimal port for the transactional text message of the sign-up phone code (PM D-dev1-15). Bound to the SMS channel
 * of the integration hub (template TRANSACTIONAL) when that is merged; until then the dev stub records it.
 */
public interface SignupTextMessages {

    void send(String phone, String text);
}
