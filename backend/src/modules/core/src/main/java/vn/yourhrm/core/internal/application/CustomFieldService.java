package vn.yourhrm.core.internal.application;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.CustomFieldTargetCatalogue;
import vn.yourhrm.core.api.CustomFieldTargetCatalogue.CustomFieldTarget;
import vn.yourhrm.core.api.CustomFields;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.core.internal.infra.EnvelopeCipher;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.SensitiveDataAccess;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The single custom-field framework (BR-CORE-086, R2-02 §5 #11): definitions per registered entity (type, validation,
 * VI/EN labels, PII class, field-level view / edit permission, masking, import/export and report exposure) and values
 * keyed by (schema, table, record id). Reads and writes go through the record's permission in scope (the owner module
 * tells where the record sits) and the field's own permission; masked values never leave the server; P3 values are
 * envelope-encrypted and every read of one is audited as a sensitive read. CORE-P2-12: P3 values of a target
 * registered as tied to one person ({@code CustomFieldTarget.subjectType}) are sealed with that data subject's key, so
 * destroying it crypto-shreds them (read back as masked, without a value); organisation targets keep the tenant key;
 * values sealed under the tenant key before stay readable (the envelope says which key).
 */
@Service
public class CustomFieldService implements CustomFields {

    private static final Set<String> TYPES = Set.of("TEXT", "NUMBER", "DATE", "BOOL", "CODE");
    private static final Set<String> PII = Set.of("P0", "P1", "P2", "P3");
    private static final Set<String> MASKS = Set.of("FULL", "LAST4", "NONE");
    private static final Pattern CODE = Pattern.compile("^[a-z][a-z0-9_]{0,39}$");
    private static final int TEXT_MAX = 2000;

    private final JdbcClient jdbc;
    private final CoreJson json;
    private final AuthorizationService authz;
    private final SensitiveDataAccess sensitive;
    private final EnvelopeCipher cipher;
    private final AuditLog audit;
    private final Map<String, Registered> targets = new LinkedHashMap<>();

    public CustomFieldService(JdbcClient jdbc, CoreJson json, AuthorizationService authz,
            SensitiveDataAccess sensitive, EnvelopeCipher cipher, AuditLog audit,
            List<CustomFieldTargetCatalogue> catalogues) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.json = json;
        this.authz = authz;
        this.sensitive = sensitive;
        this.cipher = cipher;
        for (CustomFieldTargetCatalogue c : catalogues) {
            for (CustomFieldTarget t : c.targets()) {
                if (targets.put(c.module() + "." + t.table(), new Registered(c, t)) != null) {
                    throw new IllegalStateException("Duplicate custom field target " + c.module() + "." + t.table());
                }
            }
        }
    }

    private record Registered(CustomFieldTargetCatalogue catalogue, CustomFieldTarget target) {
    }

    public record TargetView(String schema, String table, String labelVi, String labelEn, String viewPermission,
            String editPermission, String subjectType) {
    }

    public record Definition(UUID id, String targetSchema, String targetTable, String code, String labelVi,
            String labelEn, String helpVi, String helpEn, String dataType, String codeListCode,
            Map<String, Object> validation, boolean required, String piiClass, String viewPermission,
            String editPermission, String maskStyle, boolean exportable, boolean reportable, int sortOrder,
            String status, int version) {
    }

    public record DefinitionCommand(String targetSchema, String targetTable, String code, String labelVi,
            String labelEn, String helpVi, String helpEn, String dataType, String codeListCode,
            Map<String, Object> validation, Boolean required, String piiClass, String viewPermission,
            String editPermission, String maskStyle, Boolean exportable, Boolean reportable, Integer sortOrder,
            String status) {
    }

    // ================================================================================================ definitions

    public List<TargetView> targets() {
        return targets.entrySet().stream().map(e -> {
            String[] k = e.getKey().split("\\.", 2);
            CustomFieldTarget t = e.getValue().target();
            return new TargetView(k[0], k[1], t.labelVi(), t.labelEn(), t.viewPermission(), t.editPermission(),
                    t.subjectType());
        }).toList();
    }

    @Transactional(readOnly = true)
    public List<Definition> list(String schema, String table, boolean includeInactive) {
        return jdbc.sql(SELECT + """
                         where tenant_id = :t and (cast(:s as text) is null or target_schema = :s)
                           and (cast(:tb as text) is null or target_table = :tb) and (:all or status = 'ACTIVE')
                         order by target_schema, target_table, sort_order, field_code""")
                .param("t", tenant()).param("s", schema).param("tb", table).param("all", includeInactive)
                .query(this::map).list();
    }

    @Transactional(readOnly = true)
    public Definition get(UUID id) {
        return jdbc.sql(SELECT + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Custom field", id));
    }

    @Transactional
    public Definition create(DefinitionCommand c) {
        registered(c.targetSchema(), c.targetTable());
        if (c.code() == null || !CODE.matcher(c.code()).matches()) {
            throw ApiException.unprocessable("invalid-field-code",
                    "A field code has lower case letters, digits and _ (max 40), starting with a letter");
        }
        Definition d = checked(c, null);
        UUID id = Ids.newId();
        try {
            jdbc.sql("""
                            insert into core.custom_field_def (tenant_id, id, target_schema, target_table, field_code,
                                   label_vi, label_en, help_vi, help_en, data_type, code_list_code, validation,
                                   is_required, pii_class, view_permission_code, edit_permission_code, mask_style,
                                   is_exportable, is_reportable, sort_order, status, created_by, updated_by)
                            values (:t, :id, :s, :tb, :code, :vi, :en, :hvi, :hen, :type, :list, cast(:val as jsonb),
                                    :req, :pii, :vp, :ep, :mask, :exp, :rep, :sort, :status, :u, :u)""")
                    .params(params(d)).param("t", tenant()).param("id", id).param("u", user()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code",
                    "Field " + c.code() + " exists on " + c.targetSchema() + "." + c.targetTable());
        }
        return get(id);
    }

    /** Changes a definition. Target, code and type are fixed once values exist (type) or always (target, code). */
    @Transactional
    public Definition update(UUID id, DefinitionCommand c, Integer expectedVersion) {
        Definition current = get(id);
        if (expectedVersion != null && expectedVersion != current.version()) {
            throw ApiException.conflict("stale-version", "The field was changed by someone else");
        }
        boolean hasValues = jdbc.sql("""
                        select exists (select 1 from core.custom_field_value where tenant_id = :t and custom_field_def_id = :id)""")
                .param("t", tenant()).param("id", id).query(Boolean.class).single();
        if (hasValues && c.dataType() != null && !c.dataType().equals(current.dataType())) {
            throw ApiException.conflict("type-fixed", "The type of a field with values cannot change");
        }
        if (hasValues && c.piiClass() != null && ("P3".equals(c.piiClass()) != "P3".equals(current.piiClass()))) {
            throw ApiException.conflict("pii-class-fixed",
                    "A field with values cannot move in or out of P3 (encrypted storage)");
        }
        Definition d = checked(c, current);
        jdbc.sql("""
                        update core.custom_field_def set label_vi = :vi, label_en = :en, help_vi = :hvi, help_en = :hen,
                               data_type = :type, code_list_code = :list, validation = cast(:val as jsonb),
                               is_required = :req, pii_class = :pii, view_permission_code = :vp,
                               edit_permission_code = :ep, mask_style = :mask, is_exportable = :exp,
                               is_reportable = :rep, sort_order = :sort, status = :status, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .params(params(d)).param("t", tenant()).param("id", id).param("u", user()).update();
        return get(id);
    }

    // ================================================================================================ CustomFields

    @Override
    @Transactional(readOnly = true)
    public List<Field> definitions(String schema, String table) {
        registered(schema, table);
        return list(schema, table, false).stream().map(CustomFieldService::field).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<Field> exposedFields(String schema, String table, boolean forReporting) {
        return definitions(schema, table).stream()
                .filter(f -> forReporting ? f.reportable() && !"P3".equals(f.piiClass()) : f.exportable()).toList();
    }

    @Override
    @Transactional // not read-only: a P3 read writes a READ_SENSITIVE audit event
    public Map<UUID, Map<String, Value>> values(String schema, String table, Collection<UUID> recordIds) {
        Registered reg = registered(schema, table);
        List<Definition> defs = list(schema, table, false);
        Map<UUID, Map<String, Value>> out = new LinkedHashMap<>();
        if (recordIds.isEmpty()) {
            return out;
        }
        Map<UUID, Definition> byId = new LinkedHashMap<>();
        defs.forEach(d -> byId.put(d.id(), d));
        record Row(UUID defId, UUID target, String text, BigDecimal num, LocalDate date, Boolean bool, String code,
                byte[] enc) {
        }
        List<Row> rows = defs.isEmpty() ? List.of() : jdbc.sql("""
                        select custom_field_def_id, target_id, value_text, value_num, value_date, value_bool, value_code,
                               value_enc
                          from core.custom_field_value
                         where tenant_id = :t and target_schema = :s and target_table = :tb and target_id in (:ids)""")
                .param("t", tenant()).param("s", schema).param("tb", table).param("ids", List.copyOf(recordIds))
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getBigDecimal(4), rs.getObject(5, LocalDate.class), (Boolean) rs.getObject(6),
                        rs.getString(7), rs.getBytes(8)))
                .list();
        for (UUID id : recordIds) {
            AuthorizationTarget target = reg.catalogue().authorizationTarget(table, id);
            if (!authz.can(reg.target().viewPermission(), target)) {
                continue; // the record itself is out of the caller's scope
            }
            Map<String, Value> values = new LinkedHashMap<>();
            for (Row r : rows) {
                if (!r.target().equals(id) || !byId.containsKey(r.defId())) {
                    continue;
                }
                Definition d = byId.get(r.defId());
                boolean visible = d.viewPermission() == null || authz.can(d.viewPermission(), target);
                Object plain;
                if ("P3".equals(d.piiClass())) {
                    if (!visible) {
                        values.put(d.code(), new Value(null, "****", true));
                        continue;
                    }
                    try {
                        plain = r.enc() == null ? null
                                : typed(d, cipher.open(tenant(), subject(reg, table, id), context(d.id(), id), r.enc()));
                    } catch (EnvelopeCipher.SubjectShreddedException shredded) {
                        // CORE-P2-12: the person's key was destroyed (erasure); only this subject's value is gone
                        values.put(d.code(), new Value(null, null, true));
                        continue;
                    }
                    sensitive.recordSensitiveRead(d.viewPermission() == null ? reg.target().viewPermission()
                            : d.viewPermission(), schema + "." + table + "." + d.code(), id, null);
                } else {
                    plain = switch (d.dataType()) {
                        case "NUMBER" -> r.num();
                        case "DATE" -> r.date();
                        case "BOOL" -> r.bool();
                        case "CODE" -> r.code();
                        default -> r.text();
                    };
                }
                values.put(d.code(), visible ? new Value(plain, plain == null ? null : String.valueOf(plain), false)
                        : new Value(null, mask(d.maskStyle(), plain), true));
            }
            out.put(id, values);
        }
        return out;
    }

    @Override
    @Transactional
    public void save(String schema, String table, UUID recordId, Map<String, Object> values) {
        Registered reg = registered(schema, table);
        AuthorizationTarget target = reg.catalogue().authorizationTarget(table, recordId);
        if (!authz.can(reg.target().editPermission(), target)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "forbidden",
                    "No permission to change " + schema + "." + table + " " + recordId);
        }
        Map<String, Definition> defs = new LinkedHashMap<>();
        list(schema, table, false).forEach(d -> defs.put(d.code(), d));
        Map<String, String> errors = errors(defs, values);
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable("invalid-custom-field-values", "Custom field values are invalid",
                    Map.of("errors", errors));
        }
        for (Map.Entry<String, Object> e : values.entrySet()) {
            Definition d = defs.get(e.getKey());
            if (d.editPermission() != null && !authz.can(d.editPermission(), target)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "field-forbidden", "No permission to change field "
                        + d.code());
            }
            Object v = typed(d, e.getValue());
            if (v == null) {
                jdbc.sql("""
                                delete from core.custom_field_value
                                 where tenant_id = :t and custom_field_def_id = :d and target_id = :r""")
                        .param("t", tenant()).param("d", d.id()).param("r", recordId).update();
                continue;
            }
            boolean p3 = "P3".equals(d.piiClass());
            jdbc.sql("""
                            insert into core.custom_field_value (tenant_id, id, custom_field_def_id, target_schema,
                                   target_table, target_id, value_text, value_num, value_date, value_bool, value_code,
                                   value_enc, created_by, updated_by)
                            values (:t, :id, :d, :s, :tb, :r, :text, :num, :date, :bool, :code, :enc, :u, :u)
                            on conflict (tenant_id, custom_field_def_id, target_id) do update
                               set value_text = excluded.value_text, value_num = excluded.value_num,
                                   value_date = excluded.value_date, value_bool = excluded.value_bool,
                                   value_code = excluded.value_code, value_enc = excluded.value_enc,
                                   updated_by = excluded.updated_by, version = core.custom_field_value.version + 1""")
                    .param("t", tenant()).param("id", Ids.newId()).param("d", d.id()).param("s", schema)
                    .param("tb", table).param("r", recordId)
                    .param("text", !p3 && "TEXT".equals(d.dataType()) ? v : null)
                    .param("num", !p3 && "NUMBER".equals(d.dataType()) ? v : null)
                    .param("date", !p3 && "DATE".equals(d.dataType()) ? v : null)
                    .param("bool", !p3 && "BOOL".equals(d.dataType()) ? v : null)
                    .param("code", !p3 && "CODE".equals(d.dataType()) ? v : null)
                    .param("enc", p3 ? seal(reg, table, recordId, context(d.id(), recordId), String.valueOf(v)) : null)
                    .param("u", user()).update();
        }
    }

    private static final Pattern IDENTIFIER = Pattern.compile("^[a-z][a-z0-9_]{0,62}$");

    @Override
    @Transactional
    public int deleteForRecords(String schema, String table, Collection<UUID> recordIds) {
        if (schema == null || table == null || !IDENTIFIER.matcher(schema).matches()
                || !IDENTIFIER.matcher(table).matches()) {
            throw new IllegalArgumentException("Invalid custom field target " + schema + "." + table);
        }
        List<UUID> ids = recordIds == null ? List.of()
                : recordIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return 0;
        }
        int deleted = jdbc.sql("""
                        delete from core.custom_field_value
                         where tenant_id = :t and target_schema = :s and target_table = :tb and target_id in (:ids)""")
                .param("t", tenant()).param("s", schema).param("tb", table).param("ids", ids).update();
        audit.record(new AuditLog.BusinessAction("CUSTOM_FIELD_VALUES_PURGED", "core", "custom_field_value", null, null,
                Map.of("targetSchema", schema, "targetTable", table, "records", String.valueOf(ids.size()),
                        "values", String.valueOf(deleted))));
        return deleted;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> validate(String schema, String table, Map<String, Object> values) {
        registered(schema, table);
        Map<String, Definition> defs = new LinkedHashMap<>();
        list(schema, table, false).forEach(d -> defs.put(d.code(), d));
        return errors(defs, values);
    }

    // ================================================================================================ validation

    private Map<String, String> errors(Map<String, Definition> defs, Map<String, Object> values) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : values.entrySet()) {
            Definition d = defs.get(e.getKey());
            if (d == null) {
                errors.put(e.getKey(), "unknown field");
                continue;
            }
            Object raw = e.getValue();
            if (raw == null || (raw instanceof String s && s.isBlank())) {
                if (d.required()) {
                    errors.put(d.code(), "required");
                }
                continue;
            }
            String error = check(d, raw);
            if (error != null) {
                errors.put(d.code(), error);
            }
        }
        return errors;
    }

    private String check(Definition d, Object raw) {
        Map<String, Object> rules = d.validation();
        Object v;
        try {
            v = typed(d, raw);
        } catch (IllegalArgumentException | DateTimeParseException | ArithmeticException e) {
            return "not a valid " + d.dataType().toLowerCase();
        }
        switch (d.dataType()) {
            case "TEXT" -> {
                String s = (String) v;
                int max = rules.get("maxLength") instanceof Number n ? n.intValue() : TEXT_MAX;
                if (s.length() > max) {
                    return "longer than " + max;
                }
                if (rules.get("regex") instanceof String re && !Pattern.compile(re).matcher(s).matches()) {
                    return "does not match the format";
                }
            }
            case "NUMBER" -> {
                BigDecimal n = (BigDecimal) v;
                if (rules.get("min") instanceof Number min && n.compareTo(new BigDecimal(min.toString())) < 0) {
                    return "below " + min;
                }
                if (rules.get("max") instanceof Number max && n.compareTo(new BigDecimal(max.toString())) > 0) {
                    return "above " + max;
                }
                if (rules.get("scale") instanceof Number scale && n.stripTrailingZeros().scale() > scale.intValue()) {
                    return "more than " + scale + " decimals";
                }
            }
            case "DATE" -> {
                LocalDate date = (LocalDate) v;
                if (rules.get("min") instanceof String min && date.isBefore(LocalDate.parse(min))) {
                    return "before " + min;
                }
                if (rules.get("max") instanceof String max && date.isAfter(LocalDate.parse(max))) {
                    return "after " + max;
                }
            }
            case "CODE" -> {
                boolean ok = jdbc.sql("""
                                select exists (select 1 from core.v_code_value_effective
                                                where list_code = :l and value_code = :v and is_active)""")
                        .param("l", d.codeListCode()).param("v", v).query(Boolean.class).single();
                if (!ok) {
                    return "not a value of " + d.codeListCode();
                }
            }
            default -> {
            }
        }
        return null;
    }

    /** The value in the field's Java type (TEXT String, NUMBER BigDecimal, DATE LocalDate, BOOL Boolean, CODE String). */
    private static Object typed(Definition d, Object raw) {
        if (raw == null || (raw instanceof String s && s.isBlank())) {
            return null;
        }
        return switch (d.dataType()) {
            case "NUMBER" -> raw instanceof Number n ? new BigDecimal(n.toString()) : new BigDecimal(raw.toString().trim());
            case "DATE" -> raw instanceof LocalDate ld ? ld : LocalDate.parse(raw.toString().trim());
            case "BOOL" -> {
                if (raw instanceof Boolean b) {
                    yield b;
                }
                String s = raw.toString().trim().toLowerCase();
                if (!Set.of("true", "false").contains(s)) {
                    throw new IllegalArgumentException("not a boolean");
                }
                yield Boolean.valueOf(s);
            }
            default -> raw.toString();
        };
    }

    private Definition checked(DefinitionCommand c, Definition current) {
        String type = c.dataType() != null ? c.dataType() : current == null ? null : current.dataType();
        if (!TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-data-type", "dataType must be one of " + TYPES);
        }
        String labelVi = c.labelVi() != null ? c.labelVi() : current == null ? null : current.labelVi();
        if (labelVi == null || labelVi.isBlank()) {
            throw ApiException.unprocessable("label-required", "A Vietnamese label is required");
        }
        String list = "CODE".equals(type) ? (c.codeListCode() != null ? c.codeListCode()
                : current == null ? null : current.codeListCode()) : null;
        if ("CODE".equals(type)) {
            boolean exists = list != null && jdbc.sql("""
                            select exists (select 1 from core.code_list where list_code = :l)
                                or exists (select 1 from core.tenant_code_list where tenant_id = :t and list_code = :l)""")
                    .param("l", list).param("t", tenant()).query(Boolean.class).single();
            if (!exists) {
                throw ApiException.unprocessable("unknown-code-list", "A CODE field needs an existing code list");
            }
        }
        String pii = pick(c.piiClass(), current == null ? "P1" : current.piiClass());
        if (!PII.contains(pii)) {
            throw ApiException.unprocessable("invalid-pii-class", "piiClass must be P0..P3");
        }
        String mask = pick(c.maskStyle(), current == null ? "FULL" : current.maskStyle());
        if (!MASKS.contains(mask)) {
            throw ApiException.unprocessable("invalid-mask-style", "maskStyle must be FULL, LAST4 or NONE");
        }
        if ("NONE".equals(mask) && Set.of("P2", "P3").contains(pii)) {
            throw ApiException.unprocessable("mask-required", "P2 / P3 fields must be masked (FULL or LAST4)");
        }
        boolean reportable = c.reportable() != null ? c.reportable() : current != null && current.reportable();
        if (reportable && "P3".equals(pii)) {
            throw ApiException.unprocessable("p3-not-reportable", "P3 values are never published to reports");
        }
        if ("P3".equals(pii) && "CODE".equals(type)) {
            throw ApiException.unprocessable("p3-code", "A CODE field cannot be P3");
        }
        String vp = c.viewPermission() != null ? blank(c.viewPermission()) : current == null ? null : current.viewPermission();
        String ep = c.editPermission() != null ? blank(c.editPermission()) : current == null ? null : current.editPermission();
        for (String p : new String[] {vp, ep}) {
            if (p != null && !jdbc.sql("select exists (select 1 from core.permission where permission_code = :p and is_active)")
                    .param("p", p).query(Boolean.class).single()) {
                throw ApiException.unprocessable("unknown-permission", "Unknown permission " + p);
            }
        }
        if (Set.of("P2", "P3").contains(pii) && vp == null) {
            throw ApiException.unprocessable("view-permission-required",
                    "A P2 / P3 field needs a view permission (field-level access, BR-CORE-034)");
        }
        Map<String, Object> validation = c.validation() != null ? c.validation()
                : current == null ? Map.of() : current.validation();
        if (validation.get("regex") instanceof String re) {
            try {
                Pattern.compile(re);
            } catch (PatternSyntaxException e) {
                throw ApiException.unprocessable("invalid-regex", "The format pattern is not a valid expression");
            }
        }
        String status = pick(c.status(), current == null ? "ACTIVE" : current.status());
        if (!Set.of("ACTIVE", "INACTIVE").contains(status)) {
            throw ApiException.unprocessable("invalid-status", "status must be ACTIVE or INACTIVE");
        }
        return new Definition(current == null ? null : current.id(),
                current == null ? c.targetSchema() : current.targetSchema(),
                current == null ? c.targetTable() : current.targetTable(), current == null ? c.code() : current.code(),
                labelVi, pick(c.labelEn(), current == null ? null : current.labelEn()),
                pick(c.helpVi(), current == null ? null : current.helpVi()),
                pick(c.helpEn(), current == null ? null : current.helpEn()), type, list, validation,
                c.required() != null ? c.required() : current != null && current.required(), pii, vp, ep, mask,
                c.exportable() != null ? c.exportable() : current == null || current.exportable(), reportable,
                c.sortOrder() != null ? c.sortOrder() : current == null ? 0 : current.sortOrder(), status,
                current == null ? 0 : current.version());
    }

    // ================================================================================================ helpers

    /**
     * CORE-P2C-15: the clear value of a stored P3 envelope ({@code value_enc}) for the tenant export, without any user
     * check (the export runs as the tenant, no user). Subject-bound targets open with the subject's key; organisation
     * targets and values sealed before CORE-P2-12 with the tenant key. Null when the subject's key was destroyed
     * (crypto-shredded) or when the subject cannot be resolved (target no longer registered).
     */
    public String openForExport(UUID defId, String schema, String table, UUID recordId, byte[] envelope) {
        if (envelope == null) {
            return null;
        }
        Registered reg = targets.get(schema + "." + table);
        try {
            EnvelopeCipher.Subject subject = reg == null ? null : subject(reg, table, recordId);
            return cipher.open(tenant(), subject, context(defId, recordId), envelope);
        } catch (EnvelopeCipher.SubjectShreddedException shredded) {
            return null;
        } catch (IllegalStateException unresolved) {
            return null; // subject-sealed but the target is gone: nothing that can be given back
        }
    }

    private Registered registered(String schema, String table) {
        Registered r = targets.get(schema + "." + table);
        if (r == null) {
            throw ApiException.unprocessable("unknown-target", "No custom fields on " + schema + "." + table);
        }
        return r;
    }

    private Map<String, Object> params(Definition d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("s", d.targetSchema());
        m.put("tb", d.targetTable());
        m.put("code", d.code());
        m.put("vi", d.labelVi());
        m.put("en", d.labelEn());
        m.put("hvi", d.helpVi());
        m.put("hen", d.helpEn());
        m.put("type", d.dataType());
        m.put("list", d.codeListCode());
        m.put("val", json.write(d.validation()));
        m.put("req", d.required());
        m.put("pii", d.piiClass());
        m.put("vp", d.viewPermission());
        m.put("ep", d.editPermission());
        m.put("mask", d.maskStyle());
        m.put("exp", d.exportable());
        m.put("rep", d.reportable());
        m.put("sort", d.sortOrder());
        m.put("status", d.status());
        return m;
    }

    private static final String SELECT = """
            select id, target_schema, target_table, field_code, label_vi, label_en, help_vi, help_en, data_type,
                   code_list_code, validation::text, is_required, pii_class, view_permission_code,
                   edit_permission_code, mask_style, is_exportable, is_reportable, sort_order, status, version
              from core.custom_field_def
            """;

    private Definition map(ResultSet rs, int n) throws SQLException {
        return new Definition(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
                json.map(rs.getString(11)), rs.getBoolean(12), rs.getString(13), rs.getString(14), rs.getString(15),
                rs.getString(16), rs.getBoolean(17), rs.getBoolean(18), rs.getInt(19), rs.getString(20),
                rs.getInt(21));
    }

    private static Field field(Definition d) {
        return new Field(d.code(), d.labelVi(), d.labelEn(), d.dataType(), d.codeListCode(), d.required(),
                d.piiClass(), d.maskStyle(), d.validation(), d.exportable(), d.reportable(), d.sortOrder());
    }

    static String mask(String style, Object plain) {
        if (plain == null) {
            return null;
        }
        String s = String.valueOf(plain);
        return switch (style) {
            case "LAST4" -> s.length() <= 4 ? "****" : "****" + s.substring(s.length() - 4);
            case "NONE" -> s;
            default -> "****";
        };
    }

    /**
     * CORE-P2-12: the key a P3 value is sealed with depends on the target. A record tied to one person (target
     * registered with a subject type) uses that person's subject key, so an erasure that destroys the key
     * crypto-shreds the value; an organisation record keeps a per-value key under the tenant KEK.
     */
    private byte[] seal(Registered reg, String table, UUID recordId, String context, String plaintext) {
        EnvelopeCipher.Subject subject = subject(reg, table, recordId);
        return subject == null ? cipher.seal(tenant(), context, plaintext)
                : cipher.sealForSubject(tenant(), subject, context, plaintext);
    }

    /** The data subject of a record of a subject-bound target, null for an organisation record. */
    private static EnvelopeCipher.Subject subject(Registered reg, String table, UUID recordId) {
        if (!reg.target().isSubjectBound()) {
            return null;
        }
        UUID subjectId = reg.catalogue().subjectId(table, recordId);
        if (subjectId == null) {
            throw new IllegalStateException("No data subject for " + reg.catalogue().module() + "." + table + " "
                    + recordId);
        }
        return new EnvelopeCipher.Subject(reg.target().subjectType(), subjectId);
    }

    private static String context(UUID defId, UUID recordId) {
        return "core.custom_field_value:" + defId + ":" + recordId;
    }

    private static String pick(String value, String fallback) {
        return value != null ? value : fallback;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    /** For the admin list of values of one record (used by the REST layer). */
    public List<Definition> definitionsFor(String schema, String table) {
        registered(schema, table);
        return new ArrayList<>(list(schema, table, false));
    }
}
