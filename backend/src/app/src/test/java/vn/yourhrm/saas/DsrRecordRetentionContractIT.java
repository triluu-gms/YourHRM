package vn.yourhrm.saas;

import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.privacy.RetentionHandler;
import vn.yourhrm.support.RetentionHandlerContract;

/**
 * Sample use of {@link RetentionHandlerContract} (D-dev2-13) on SaaS's own handler of {@code PRIVACY_DSR_RECORD}:
 * closed data subject requests lose their free text once past the cut-off. A module copies this class for its own
 * category: find its handler, seed three records per tenant, say when a record is untouched.
 */
class DsrRecordRetentionContractIT extends RetentionHandlerContract {

    @Autowired
    List<RetentionHandler> handlers;

    @Override
    protected RetentionHandler handler() {
        return handlers.stream().filter(h -> "saas".equals(h.module()) && h.categories().contains(category()))
                .findFirst().orElseThrow();
    }

    @Override
    protected String category() {
        return "PRIVACY_DSR_RECORD";
    }

    @Override
    protected Seeded seed(UUID tenant) {
        UUID held = Ids.newId();
        return new Seeded(closedDsr(tenant, Ids.newId(), "4 years"), closedDsr(tenant, held, "4 years"), held,
                closedDsr(tenant, Ids.newId(), "1 year"));
    }

    @Override
    protected boolean untouched(UUID tenant, UUID record) {
        return ADMIN.queryForObject("""
                select description is not null and decision_note is not null from saas.data_subject_request
                 where tenant_id = ? and id = ?""", Boolean.class, tenant, record);
    }

    private UUID closedDsr(UUID tenant, UUID subject, String closedAgo) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into saas.data_subject_request (tenant_id, id, subject_type, subject_id, request_type, received_at,
                       due_at, status, completed_at, description, decision_note)
                values (?, ?, 'PERSON', ?, 'ACCESS', now() - cast(? as interval) - interval '10 days',
                        now() - cast(? as interval), 'COMPLETED', now() - cast(? as interval), 'Tôi muốn xem hồ sơ',
                        'Đã gửi bản sao')""", tenant, id, subject, closedAgo, closedAgo, closedAgo);
        return id;
    }
}
