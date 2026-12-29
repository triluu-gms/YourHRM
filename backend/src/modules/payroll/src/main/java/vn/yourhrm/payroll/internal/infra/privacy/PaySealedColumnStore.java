package vn.yourhrm.payroll.internal.infra.privacy;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;

/**
 * Reads the sealed P3 columns of one Payroll table for a page of rows (tenant export, BR-SAAS-018): the row id, the
 * data subject whose key sealed them, the key version and the ciphertexts. The table and column names come from the
 * fixed specs of the caller, never from input.
 */
@Component
public class PaySealedColumnStore {

    /** One row: subject id (null when the row names none), key version (null = 1) and column → ciphertext. */
    public record SealedRow(UUID id, UUID subjectId, Integer keyVersion, Map<String, byte[]> sealed) {
    }

    private final PayDb db;

    public PaySealedColumnStore(PayDb db) {
        this.db = db;
    }

    /**
     * @param subjectColumn column holding the data subject id ({@code id} when the row is the subject itself)
     * @param keyColumn     column holding the subject key version
     */
    public List<SealedRow> rows(UUID tenantId, String table, String subjectColumn, String keyColumn,
            List<String> columns, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String sql = "select id, " + subjectColumn + ", " + keyColumn + ", " + String.join(", ", columns)
                + " from " + table + " where tenant_id = :t and id = any(cast(:ids as uuid[])) order by id";
        return db.jdbc().sql(sql).param("t", tenantId)
                .param("ids", ids.stream().map(UUID::toString).toArray(String[]::new))
                .query((rs, n) -> {
                    Map<String, byte[]> m = new LinkedHashMap<>();
                    for (String c : columns) {
                        m.put(c, rs.getBytes(c));
                    }
                    int kv = rs.getInt(3);
                    return new SealedRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.wasNull() ? null : kv, m);
                }).list();
    }
}
