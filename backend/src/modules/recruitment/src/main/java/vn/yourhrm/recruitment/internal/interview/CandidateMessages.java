package vn.yourhrm.recruitment.internal.interview;

import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.pipeline.CandidateMessageService;

/**
 * Messages to a candidate (interview invitation and reminders, assessment, offer sent; BR-REC-030/035/045) through
 * the candidate communication service: sent, and shown on the candidate's timeline, when the tenant configured a
 * template for the event ({@link CandidateMessageService#sendAutomatic}); otherwise nothing is sent. {@code refs} are
 * ids and dates only.
 */
@Component
public class CandidateMessages {

    private final CandidateMessageService messages;

    public CandidateMessages(CandidateMessageService messages) {
        this.messages = messages;
    }

    /** Asks for {@code messageCode} (an event name such as {@code rec.InterviewScheduled}) to be sent. */
    public void send(UUID candidateId, String messageCode, Map<String, Object> refs) {
        messages.sendAutomatic(candidateId, messageCode, refs);
    }

    /** True when the tenant configured a template for {@code messageCode} (so a portal link is worth issuing). */
    public boolean configured(String messageCode) {
        return messages.hasActiveTemplate(messageCode);
    }
}
