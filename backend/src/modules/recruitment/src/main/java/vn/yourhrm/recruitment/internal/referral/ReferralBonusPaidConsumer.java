package vn.yourhrm.recruitment.internal.referral;

import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.recruitment.internal.hire.HireInbox;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * Bus consumer {@value #NAME} of {@code pay.ReferralBonusPaid} v1 {referralId, paidOn, payrollRunId}, by CONTRACT
 * (GAP-051: Payroll has no producer yet). Deduped in {@code rec.inbox_message}.
 */
@Component
class ReferralBonusPaidConsumer implements BusConsumer {

    static final String NAME = "rec.ReferralBonusPaid";
    static final String TYPE = "pay.ReferralBonusPaid";

    private final HireInbox inbox;
    private final ReferralService referrals;
    private final JsonMapper json;

    ReferralBonusPaidConsumer(HireInbox inbox, ReferralService referrals, JsonMapper json) {
        this.inbox = inbox;
        this.referrals = referrals;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(TYPE);
    }

    @Override
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        JsonNode paid = p.get("paidOn");
        HireInbox.Outcome outcome = inbox.receive(NAME, event.eventId(), event.eventType(),
                () -> referrals.bonusPaid(UUID.fromString(p.get("referralId").asString()),
                        paid == null || paid.isNull() ? null : LocalDate.parse(paid.asString())));
        if (outcome == HireInbox.Outcome.FAILED) {
            throw new IllegalStateException(TYPE + " failed in Recruitment (" + NAME + ")");
        }
    }
}
