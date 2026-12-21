package vn.yourhrm.saas.internal.infra.onboarding;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.SaasDb;

/** {@code saas.onboarding_step_state} (BR-SAAS-074), inside the caller's SaaS transaction (tenant context, RLS). */
@Component
public class OnboardingStore {

    public record StepState(String stepCode, String state, String note, UUID setBy, Instant setAt) {
    }

    private final SaasDb db;

    public OnboardingStore(SaasDb db) {
        this.db = db;
    }

    public List<StepState> states(UUID tenant) {
        return db.jdbc().sql("""
                        select step_code, state, note, set_by, set_at from saas.onboarding_step_state
                         where tenant_id = :t order by step_code""")
                .param("t", tenant)
                .query((rs, n) -> new StepState(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), rs.getTimestamp(5).toInstant()))
                .list();
    }

    public void set(UUID tenant, String step, String state, String note, UUID actor) {
        db.jdbc().sql("""
                        insert into saas.onboarding_step_state (tenant_id, step_code, state, note, set_by)
                        values (:t, :s, :st, :n, :a)
                        on conflict (tenant_id, step_code) do update set state = excluded.state, note = excluded.note,
                               set_by = excluded.set_by, set_at = now()""")
                .param("t", tenant).param("s", step).param("st", state).param("n", note).param("a", actor).update();
    }

    public boolean clear(UUID tenant, String step) {
        return db.jdbc().sql("delete from saas.onboarding_step_state where tenant_id = :t and step_code = :s")
                .param("t", tenant).param("s", step).update() > 0;
    }
}
