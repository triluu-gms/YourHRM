package vn.yourhrm.core.internal.web;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.TenantCodeListService;
import vn.yourhrm.core.internal.application.TenantCodeListService.ListCommand;
import vn.yourhrm.core.internal.application.TenantCodeListService.ListView;
import vn.yourhrm.core.internal.application.TenantCodeListService.ValueCommand;
import vn.yourhrm.core.internal.application.TenantCodeListService.ValueView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Administration of the tenant's code lists and values (BR-CORE-083). Reading values for forms stays on the public
 * {@code /master-data/code-lists} endpoints.
 */
@RestController
@RequestMapping("/api/v1/core/code-list-admin")
class TenantCodeListController {

    private final TenantCodeListService lists;

    TenantCodeListController(TenantCodeListService lists) {
        this.lists = lists;
    }

    record ListRequest(String listCode, String nameVi, String nameEn, String description, Boolean active) {

        ListCommand command() {
            return new ListCommand(listCode, nameVi, nameEn, description, active);
        }
    }

    record ValueRequest(String valueCode, String labelVi, String labelEn, Integer sortOrder,
            Map<String, Object> attributes, Boolean active, LocalDate validFrom, LocalDate validTo, Integer version) {

        ValueCommand command() {
            return new ValueCommand(valueCode, labelVi, labelEn, sortOrder, attributes, active, validFrom, validTo);
        }
    }

    @GetMapping
    @RequiresPermission(value = CorePermissions.CODE_LIST_MANAGE, tenantWide = true)
    public List<ListView> lists() {
        return lists.lists();
    }

    @PostMapping
    @RequiresPermission(value = CorePermissions.CODE_LIST_MANAGE, tenantWide = true)
    public ResponseEntity<ListView> create(@RequestBody ListRequest req) {
        ListView v = lists.createList(req.command());
        return ResponseEntity.created(URI.create("/api/v1/core/code-list-admin/" + v.listCode())).body(v);
    }

    @PutMapping("/{listCode}")
    @RequiresPermission(value = CorePermissions.CODE_LIST_MANAGE, tenantWide = true)
    public ListView update(@PathVariable String listCode, @RequestBody ListRequest req) {
        return lists.updateList(listCode, req.command());
    }

    @GetMapping("/{listCode}/values")
    @RequiresPermission(value = CorePermissions.CODE_LIST_MANAGE, tenantWide = true)
    public List<ValueView> values(@PathVariable String listCode) {
        return lists.values(listCode);
    }

    @PostMapping("/{listCode}/values")
    @RequiresPermission(value = CorePermissions.CODE_LIST_MANAGE, tenantWide = true)
    public ResponseEntity<ValueView> addValue(@PathVariable String listCode, @RequestBody ValueRequest req) {
        ValueView v = lists.addValue(listCode, req.command());
        return ResponseEntity.created(URI.create("/api/v1/core/code-list-admin/" + listCode + "/values/"
                + v.valueCode())).body(v);
    }

    @PutMapping("/{listCode}/values/{valueCode}")
    @RequiresPermission(value = CorePermissions.CODE_LIST_MANAGE, tenantWide = true)
    public ValueView updateValue(@PathVariable String listCode, @PathVariable String valueCode,
            @RequestBody ValueRequest req) {
        return lists.updateValue(listCode, valueCode, req.command(), req.version());
    }

    /** Hides a vendor value for the tenant. */
    @PostMapping("/{listCode}/values/{valueCode}/deactivate")
    @RequiresPermission(value = CorePermissions.CODE_LIST_MANAGE, tenantWide = true)
    public ValueView deactivate(@PathVariable String listCode, @PathVariable String valueCode) {
        return lists.deactivateVendorValue(listCode, valueCode);
    }

    /** Brings a hidden vendor value back. */
    @DeleteMapping("/{listCode}/values/{valueCode}/override")
    @RequiresPermission(value = CorePermissions.CODE_LIST_MANAGE, tenantWide = true)
    public ValueView restore(@PathVariable String listCode, @PathVariable String valueCode) {
        return lists.restoreVendorValue(listCode, valueCode);
    }
}
