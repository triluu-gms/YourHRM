package vn.yourhrm.core.internal.web;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.CustomFields.Field;
import vn.yourhrm.core.api.CustomFields.Value;
import vn.yourhrm.core.internal.application.CustomFieldService;
import vn.yourhrm.core.internal.application.CustomFieldService.Definition;
import vn.yourhrm.core.internal.application.CustomFieldService.DefinitionCommand;
import vn.yourhrm.core.internal.application.CustomFieldService.TargetView;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Custom field definitions and the values of one record (BR-CORE-086). */
@RestController
@RequestMapping("/api/v1/core")
class CustomFieldController {

    private final CustomFieldService fields;

    CustomFieldController(CustomFieldService fields) {
        this.fields = fields;
    }

    record DefinitionRequest(String targetSchema, String targetTable, String code, String labelVi, String labelEn,
            String helpVi, String helpEn, String dataType, String codeListCode, Map<String, Object> validation,
            Boolean required, String piiClass, String viewPermission, String editPermission, String maskStyle,
            Boolean exportable, Boolean reportable, Integer sortOrder, String status, Integer version) {

        DefinitionCommand command() {
            return new DefinitionCommand(targetSchema, targetTable, code, labelVi, labelEn, helpVi, helpEn, dataType,
                    codeListCode, validation, required, piiClass, viewPermission, editPermission, maskStyle,
                    exportable, reportable, sortOrder, status);
        }
    }

    /** The fields of a record with their (masked) values, for a form. */
    record RecordValues(List<Field> fields, Map<String, Value> values) {
    }

    @GetMapping("/custom-fields/targets")
    @RequiresPermission(value = CorePermissions.CUSTOM_FIELD_VIEW, tenantWide = true)
    public List<TargetView> targets() {
        return fields.targets();
    }

    @GetMapping("/custom-fields")
    @RequiresPermission(value = CorePermissions.CUSTOM_FIELD_VIEW, tenantWide = true)
    public List<Definition> list(@RequestParam(name = "targetSchema", required = false) String schema,
            @RequestParam(name = "targetTable", required = false) String table,
            @RequestParam(name = "includeInactive", defaultValue = "false") boolean includeInactive) {
        return fields.list(schema, table, includeInactive);
    }

    @GetMapping("/custom-fields/{id}")
    @RequiresPermission(value = CorePermissions.CUSTOM_FIELD_VIEW, tenantWide = true)
    public Definition get(@PathVariable UUID id) {
        return fields.get(id);
    }

    @PostMapping("/custom-fields")
    @RequiresPermission(value = CorePermissions.CUSTOM_FIELD_MANAGE, tenantWide = true)
    public ResponseEntity<Definition> create(@RequestBody DefinitionRequest req) {
        Definition d = fields.create(req.command());
        return ResponseEntity.created(URI.create("/api/v1/core/custom-fields/" + d.id())).body(d);
    }

    @PutMapping("/custom-fields/{id}")
    @RequiresPermission(value = CorePermissions.CUSTOM_FIELD_MANAGE, tenantWide = true)
    public Definition update(@PathVariable UUID id, @RequestBody DefinitionRequest req) {
        return fields.update(id, req.command(), req.version());
    }

    @GetMapping("/custom-field-values/{schema}/{table}/{recordId}")
    @PublicEndpoint(reason = "Checked per record: the target's view permission in scope, then each field's permission")
    public RecordValues values(@PathVariable String schema, @PathVariable String table, @PathVariable UUID recordId) {
        Map<String, Value> values = fields.values(schema, table, List.of(recordId)).get(recordId);
        if (values == null) {
            throw new vn.yourhrm.shared.common.error.ApiException(org.springframework.http.HttpStatus.FORBIDDEN,
                    "forbidden", "No permission to read " + schema + "." + table + " " + recordId);
        }
        return new RecordValues(fields.definitions(schema, table), values);
    }

    @PutMapping("/custom-field-values/{schema}/{table}/{recordId}")
    @PublicEndpoint(reason = "Checked per record: the target's edit permission in scope, then each field's permission")
    public RecordValues save(@PathVariable String schema, @PathVariable String table, @PathVariable UUID recordId,
            @RequestBody Map<String, Object> values) {
        fields.save(schema, table, recordId, values);
        return values(schema, table, recordId);
    }
}
