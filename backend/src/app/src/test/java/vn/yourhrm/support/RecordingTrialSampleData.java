package vn.yourhrm.support;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import vn.yourhrm.saas.api.TrialSampleData;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Test provider of trial sample data (D-dev1-16): records each call and the tenant context it ran in. */
public class RecordingTrialSampleData implements TrialSampleData {

    public record Call(String op, UUID tenantId, UUID batchId, UUID boundTenant) {
    }

    private final List<Call> calls = new CopyOnWriteArrayList<>();

    @Override
    public String module() {
        return "test";
    }

    @Override
    public void load(UUID tenantId, UUID batchId) {
        calls.add(new Call("load", tenantId, batchId, TenantContext.current().tenantId()));
    }

    @Override
    public void remove(UUID tenantId, UUID batchId) {
        calls.add(new Call("remove", tenantId, batchId, TenantContext.current().tenantId()));
    }

    public List<Call> calls(UUID tenantId) {
        return calls.stream().filter(c -> c.tenantId().equals(tenantId)).toList();
    }
}
