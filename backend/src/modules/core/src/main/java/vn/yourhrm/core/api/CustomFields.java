package vn.yourhrm.core.api;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Custom fields of registered entities (BR-CORE-086) for the owner modules, imports, exports and reports. Every call
 * applies the caller's permissions: the record's view / edit permission in scope, plus the field's own view / edit
 * permission; a value the caller may not see is masked on the server and never leaves it in clear.
 */
public interface CustomFields {

    /** ACTIVE definitions of an entity, in display order. */
    List<Field> definitions(String schema, String table);

    /** Values of the records (record id → field code → value), masked for the caller. */
    Map<UUID, Map<String, Value>> values(String schema, String table, Collection<UUID> recordIds);

    /**
     * Validates and stores values of one record (field code → value; {@code null} clears). Runs in the caller's
     * transaction. Throws 422 {@code invalid-custom-field-values} with the field errors.
     */
    void save(String schema, String table, UUID recordId, Map<String, Object> values);

    /**
     * CORE-P2C-10: deletes every custom-field value (P0..P3, any field, active or not) of the given records of an
     * entity, e.g. when People fully anonymises a person ({@code hr.person} and the person's {@code hr.employment}
     * records). A system call of the owner module, which has already authorised the erasure: no user permission is
     * checked here. Runs in Core's own transaction (idempotent: deleting again finds nothing) and audits
     * {@code CUSTOM_FIELD_VALUES_PURGED} with counts only, never values or record ids.
     *
     * @return how many values were deleted
     */
    int deleteForRecords(String schema, String table, Collection<UUID> recordIds);

    /** Field code → error message for the given values; empty when valid. For import validators (dry run). */
    Map<String, String> validate(String schema, String table, Map<String, Object> values);

    /**
     * Columns an import template / export / report may carry: ACTIVE fields flagged exportable (or reportable when
     * {@code forReporting}); P3 fields are never reportable.
     */
    List<Field> exposedFields(String schema, String table, boolean forReporting);

    /**
     * @param dataType  TEXT, NUMBER, DATE, BOOL or CODE
     * @param piiClass  P0..P3 (P3 values are encrypted)
     * @param maskStyle FULL, LAST4 or NONE
     */
    record Field(String code, String labelVi, String labelEn, String dataType, String codeListCode, boolean required,
            String piiClass, String maskStyle, Map<String, Object> validation, boolean exportable,
            boolean reportable, int sortOrder) {
    }

    /** {@code value} is null when masked; {@code display} is the masked text (e.g. {@code ****1234}) or the value. */
    record Value(Object value, String display, boolean masked) {
    }
}
