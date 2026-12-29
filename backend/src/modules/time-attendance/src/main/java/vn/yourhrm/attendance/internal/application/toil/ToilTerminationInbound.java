package vn.yourhrm.attendance.internal.application.toil;

import java.time.LocalDate;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.application.leave.ToilLeaverLeaves;
import vn.yourhrm.attendance.internal.infra.AttInbox;
import vn.yourhrm.attendance.internal.infra.AttInbox.Outcome;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;

/**
 * Entry of {@code people.EmployeeTerminated} into the TOIL settlement (D-ta-dev3-11, Dev3 ta-p2-r2): one T&amp;A
 * transaction around the inbox dedupe and the handler (a savepoint: a failing handler leaves a FAILED inbox row only).
 */
@Component
class ToilTerminationInbound {

    private final AttInbox inbox;
    private final ToilService toil;
    private final ToilLeaverLeaves leaves; // Dev3 ta-p2-r3

    ToilTerminationInbound(AttInbox inbox, ToilService toil, ToilLeaverLeaves leaves) {
        this.inbox = inbox;
        this.toil = toil;
        this.leaves = leaves;
    }

    @AttTransactional
    public Outcome receive(EmployeeTerminated e) {
        LocalDate lwd = ToilTerminationListener.lastWorkingDay(e);
        return inbox.handle(ToilTerminationListener.CONSUMER, inbox.contentId(e.eventType(), e), e.eventType(), () -> {
            if (lwd == null) {
                return false;
            }
            // Dev3 ta-p2-r3 (D-ta-r2-dev3-03): pending TOIL leave after the LWD goes first; the rest keeps its reserve
            ToilLeaverLeaves.Prepared prepared = leaves.beforeSettlement(e.employmentId(), lwd);
            toil.autoSettleTermination(e.employmentId(), lwd, prepared.reservedMin(), e.eventType());
            return true;
        });
    }
}
