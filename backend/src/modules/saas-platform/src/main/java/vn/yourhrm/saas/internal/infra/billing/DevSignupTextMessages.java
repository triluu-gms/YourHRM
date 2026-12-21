package vn.yourhrm.saas.internal.infra.billing;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.billing.SignupTextMessages;

/** Dev / test stand-in of the SMS channel: keeps the messages in memory, never sends them. */
@Component
@ConditionalOnProperty(name = "yhrm.saas.signup.sms", havingValue = "dev", matchIfMissing = true)
public class DevSignupTextMessages implements SignupTextMessages {

    private static final Logger log = LoggerFactory.getLogger(DevSignupTextMessages.class);

    public record Sent(String phone, String text) {
    }

    private final List<Sent> sent = new CopyOnWriteArrayList<>();

    @Override
    public void send(String phone, String text) {
        sent.add(new Sent(phone, text));
        log.info("Dev SMS to {}***: (code not logged)", phone.length() > 4 ? phone.substring(0, 4) : "");
    }

    public List<Sent> sent() {
        return List.copyOf(sent);
    }
}
