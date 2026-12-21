package vn.yourhrm.recruitment.internal.pipeline;

import org.springframework.stereotype.Component;

/**
 * Default {@link CandidateMessageGateway} until Core / SaaS offer delivery to external addresses: the message is logged
 * on the candidate timeline as QUEUED and nothing leaves the system (no external call). REC-INTEGRATE.
 */
@Component
class QueuedMessageGateway implements CandidateMessageGateway {

    @Override
    public Delivery send(Outgoing message) {
        return new Delivery("QUEUED", "local-" + message.messageId(), null);
    }
}
