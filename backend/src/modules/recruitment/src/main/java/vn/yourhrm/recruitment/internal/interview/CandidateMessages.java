package vn.yourhrm.recruitment.internal.interview;

import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Messages to a candidate (interview invitation and reminders, offer sent / expired; BR-REC-030/035/045). Core's
 * notification centre reaches tenant users only (no external addresses in Phase 1) and candidate communications are
 * the candidates slice's (BR-REC-030, Dev2), so this class only records the intent: it logs the message code and ids,
 * never the address or any personal data. // REC-INTEGRATE: send through Dev2's candidate communication service.
 */
@Component
public class CandidateMessages {

    private static final Logger log = LoggerFactory.getLogger(CandidateMessages.class);

    /** Asks for {@code messageCode} to be sent to the candidate; {@code refs} are ids and dates only. */
    public void send(UUID candidateId, String messageCode, Map<String, Object> refs) {
        log.info("Candidate message {} for candidate {} queued (no candidate channel yet): {}", messageCode,
                candidateId, refs.keySet());
    }
}
