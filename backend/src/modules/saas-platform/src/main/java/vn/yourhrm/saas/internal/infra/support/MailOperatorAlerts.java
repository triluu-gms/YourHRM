package vn.yourhrm.saas.internal.infra.support;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.yourhrm.saas.internal.application.mail.MailTransport;
import vn.yourhrm.saas.internal.application.mail.MailTransport.OutgoingMail;
import vn.yourhrm.saas.internal.application.support.OperatorAlerts;

/**
 * {@link OperatorAlerts} by e-mail to {@code yhrm.saas.security.alert-recipients} (comma separated) through the
 * platform relay ({@link MailTransport}, the VN relay of system e-mail). Every alert is also logged; without recipients
 * only the log remains, and a production start warns about it. The last alerts are kept in memory (tests, console).
 */
@Component
public class MailOperatorAlerts implements OperatorAlerts {

    private static final Logger log = LoggerFactory.getLogger(MailOperatorAlerts.class);
    private static final int KEPT = 100;

    private final MailTransport transport;
    private final List<String> recipients;
    private final String consoleUrl;
    private final Environment env;
    private final Deque<Alert> recent = new ArrayDeque<>();

    public MailOperatorAlerts(MailTransport transport,
            @Value("${yhrm.saas.security.alert-recipients:}") String recipients,
            @Value("${yhrm.platform.console-url:}") String consoleUrl, Environment env) {
        this.transport = transport;
        this.recipients = Arrays.stream(recipients.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
        this.consoleUrl = consoleUrl.replaceAll("/+$", "");
        this.env = env;
    }

    @EventListener(ApplicationReadyEvent.class)
    void warnWhenUnconfigured() {
        if (recipients.isEmpty() && env.acceptsProfiles(Profiles.of("prod", "production"))) {
            log.warn("yhrm.saas.security.alert-recipients is not set: break-glass security alerts go to the log only");
        }
    }

    @Override
    public void raise(Alert alert) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send(alert);
                }
            });
        } else {
            send(alert);
        }
    }

    /** The last alerts raised, newest last. */
    public synchronized List<Alert> recent() {
        return List.copyOf(recent);
    }

    void send(Alert a) {
        synchronized (this) {
            recent.addLast(a);
            while (recent.size() > KEPT) {
                recent.removeFirst();
            }
        }
        log.error("OPERATOR ALERT {}: request {} tenants {} due {}", a.type(), a.requestId(), a.tenantIds(), a.dueAt());
        for (String to : recipients) {
            try {
                transport.send(mail(a, to));
            } catch (RuntimeException e) {
                log.error("Operator alert {} could not be e-mailed to {}: {}", a.type(), to, e.toString());
            }
        }
    }

    OutgoingMail mail(Alert a, String to) {
        String subject = "[YourHRM security] " + a.type() + " " + a.requestId();
        String tenants = a.tenantIds() == null ? "" : a.tenantIds().stream().map(Object::toString)
                .collect(Collectors.joining(", "));
        String link = consoleUrl + (a.link() == null ? "" : a.link());
        String body = "Alert: " + a.type() + "\n"
                + "Request: " + a.requestId() + (a.incidentRef() == null ? "" : " (incident " + a.incidentRef() + ")")
                + "\n"
                + "Tenants: " + tenants + "\n"
                + "Due: " + (a.dueAt() == null ? "-" : a.dueAt().toString()) + "\n"
                + "Console: " + link + "\n";
        return new OutgoingMail("YourHRM security", null, to, subject, body, false, null, null, null);
    }
}
