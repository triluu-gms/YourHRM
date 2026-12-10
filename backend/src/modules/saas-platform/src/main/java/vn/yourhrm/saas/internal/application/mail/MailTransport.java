package vn.yourhrm.saas.internal.application.mail;

/**
 * The SMTP relay behind the system e-mail (DKIM / SPF / DMARC on the platform domain, VN-hosted: BR-SAAS-024).
 * {@code SmtpMailTransport} is the real adapter; tests replace it.
 */
public interface MailTransport {

    /** One message, From = {@code "<senderName>" <platform from address>}. */
    record OutgoingMail(String senderName, String replyTo, String to, String subject, String body, boolean html,
            String attachmentName, String attachmentType, byte[] attachment) {
    }

    /** A refusal that retrying cannot fix (invalid address, message rejected). */
    class PermanentFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public PermanentFailure(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Sends; returns the provider message id. Throws {@link PermanentFailure} or any other exception (retried). */
    String send(OutgoingMail mail);
}
