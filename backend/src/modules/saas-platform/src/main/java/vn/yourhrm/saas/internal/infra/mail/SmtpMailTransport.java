package vn.yourhrm.saas.internal.infra.mail;

import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.mail.MailTransport;

/**
 * SMTP through Spring's {@link JavaMailSender} ({@code spring.mail.host}, e.g. Mailpit {@code localhost:1025} in the
 * local stack, the VN relay in production). The From address is the platform's ({@code yhrm.saas.mail.from}); the
 * tenant's name is its display name and its mailbox the Reply-To. Without {@code spring.mail.host} sending fails and
 * the job retries (messages wait in the queue until the relay is configured).
 */
@Component
public class SmtpMailTransport implements MailTransport {

    private final ObjectProvider<JavaMailSender> sender;
    private final String from;

    public SmtpMailTransport(ObjectProvider<JavaMailSender> sender,
            @Value("${yhrm.saas.mail.from:no-reply@yourhrm.vn}") String from) {
        this.sender = sender;
        this.from = from;
    }

    @Override
    public String send(OutgoingMail m) {
        JavaMailSender smtp = sender.getIfAvailable();
        if (smtp == null) {
            throw new IllegalStateException("No SMTP relay configured (spring.mail.host)");
        }
        try {
            MimeMessage msg = smtp.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(msg, m.attachment() != null, StandardCharsets.UTF_8.name());
            String address = m.fromAddress() == null ? from : m.fromAddress();
            h.setFrom(new InternetAddress(address, m.senderName(), StandardCharsets.UTF_8.name()));
            if (m.fromAddress() != null) {
                // bounces still go to the platform mailbox, which reports them back (BR-SAAS-066)
                msg.setSender(new InternetAddress(from));
            }
            if (m.replyTo() != null) {
                h.setReplyTo(m.replyTo());
            }
            h.setTo(new InternetAddress(m.to(), true));
            h.setSubject(m.subject());
            h.setText(m.body(), m.html());
            if (m.attachment() != null) {
                h.addAttachment(m.attachmentName(), new ByteArrayResource(m.attachment()), m.attachmentType());
            }
            smtp.send(msg);
            return msg.getMessageID();
        } catch (AddressException e) {
            throw new PermanentFailure("Invalid address", e);
        } catch (MailSendException e) {
            if (e.getFailedMessages().values().stream().anyMatch(SendFailedException.class::isInstance)) {
                throw new PermanentFailure("Rejected by the relay: " + e.getMessage(), e);
            }
            throw e;
        } catch (MessagingException | UnsupportedEncodingException e) {
            throw new IllegalStateException("E-mail could not be built: " + e.getMessage(), e);
        }
    }
}
