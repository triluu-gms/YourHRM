package vn.yourhrm.saas.internal.application.mail;

/**
 * The SMTP relay behind the system e-mail (DKIM / SPF / DMARC on the platform domain, VN-hosted: BR-SAAS-024).
 * {@code SmtpMailTransport} is the real adapter; tests replace it.
 */
public interface MailTransport {

    /**
     * One message, From = {@code "<senderName>" <fromAddress>}; {@code fromAddress} null = the platform address. A
     * tenant's own address is set only for its verified sender domain (BR-SAAS-029: SPF includes the relay, DKIM
     * selector delegated to the platform key, so the relay signs for that domain).
     */
    record OutgoingMail(String senderName, String replyTo, String to, String subject, String body, boolean html,
            String attachmentName, String attachmentType, byte[] attachment, String fromAddress) {

        /** From the platform address. */
        public OutgoingMail(String senderName, String replyTo, String to, String subject, String body, boolean html,
                String attachmentName, String attachmentType, byte[] attachment) {
            this(senderName, replyTo, to, subject, body, html, attachmentName, attachmentType, attachment, null);
        }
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
