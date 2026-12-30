package vn.yourhrm.people.internal.application.checklist;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.domain.checklist.ChecklistRules;
import vn.yourhrm.people.internal.domain.checklist.ChecklistRules.Candidate;
import vn.yourhrm.people.internal.domain.checklist.TaskDefinition;
import vn.yourhrm.people.internal.domain.checklist.TaskDefinition.Parsed;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Checklist templates (BR-PPL-060): per event (ONBOARDING, OFFBOARDING, TRANSFER), legal entity (empty = all) and
 * employee category (empty = all), each with its tasks (owner role, due offset, mandatory flag, attachment
 * requirement, category). At most one ACTIVE template per event x legal entity x category; a change never touches
 * checklists already opened from the template (they copied its tasks).
 */
@Service
public class ChecklistTemplateService {

    /** What HR saves. {@code tasks}: objects with the {@link TaskDefinition} field names. */
    public record TemplateRequest(String code, String eventType, UUID legalEntityId, String employeeCategoryCode,
            String name, String nameEn, String description, List<Map<String, Object>> tasks, Boolean active,
            Integer version) {
    }

    public record TemplateView(UUID id, String code, String eventType, UUID legalEntityId, String employeeCategoryCode,
            String name, String nameEn, String description, List<TaskDefinition> tasks, boolean active,
            Instant updatedAt, int version) {
    }

    private final HrDb db;
    private final HrJson json;
    private final AuthorizationService authz;

    public ChecklistTemplateService(HrDb db, HrJson json, AuthorizationService authz) {
        this.db = db;
        this.json = json;
        this.authz = authz;
    }

    @HrTransactional(readOnly = true)
    public List<TemplateView> list(String eventType) {
        requireTenantWide(PeoplePermissions.CHECKLIST_TEMPLATE_VIEW);
        return db.jdbc().sql(SELECT + " where tenant_id = :t and (cast(:e as text) is null or event_type = :e)"
                        + " order by event_type, is_active desc, name")
                .param("t", tenant()).param("e", eventType == null ? null : eventType.toUpperCase(Locale.ROOT))
                .query((rs, n) -> view(rs)).list();
    }

    @HrTransactional(readOnly = true)
    public TemplateView get(UUID id) {
        requireTenantWide(PeoplePermissions.CHECKLIST_TEMPLATE_VIEW);
        return find(id).orElseThrow(() -> ApiException.notFound("Checklist template", id));
    }

    @HrTransactional
    public TemplateView create(TemplateRequest r) {
        requireTenantWide(PeoplePermissions.CHECKLIST_TEMPLATE_UPDATE);
        Normalised n = normalise(r);
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.checklist_template (tenant_id, id, code, legal_entity_id, event_type, name,
                                   name_en, description, employee_category_code, task_definitions, is_active,
                                   created_by, updated_by)
                            values (:t, :id, :code, :le, :ev, :name, :en, :d, :cat, cast(:tasks as jsonb), :active,
                                    :u, :u)""")
                    .param("t", tenant()).param("id", id).param("code", n.code).param("le", r.legalEntityId())
                    .param("ev", n.eventType).param("name", n.name).param("en", blank(r.nameEn()))
                    .param("d", blank(r.description())).param("cat", n.category).param("tasks", n.tasksJson)
                    .param("active", r.active() == null || r.active()).param("u", actor()).update();
        } catch (DuplicateKeyException e) {
            throw duplicate();
        }
        return get(id);
    }

    @HrTransactional
    public TemplateView update(UUID id, TemplateRequest r) {
        requireTenantWide(PeoplePermissions.CHECKLIST_TEMPLATE_UPDATE);
        TemplateView current = find(id).orElseThrow(() -> ApiException.notFound("Checklist template", id));
        if (r.version() == null || r.version() != current.version()) {
            throw ApiException.conflict("stale-version", "The template was changed by someone else; reload it");
        }
        Normalised n = normalise(r);
        try {
            db.jdbc().sql("""
                            update hr.checklist_template
                               set code = :code, legal_entity_id = :le, event_type = :ev, name = :name, name_en = :en,
                                   description = :d, employee_category_code = :cat,
                                   task_definitions = cast(:tasks as jsonb), is_active = :active,
                                   updated_by = :u, updated_at = now(), version = version + 1
                             where tenant_id = :t and id = :id and version = :v""")
                    .param("code", n.code).param("le", r.legalEntityId()).param("ev", n.eventType)
                    .param("name", n.name).param("en", blank(r.nameEn())).param("d", blank(r.description()))
                    .param("cat", n.category).param("tasks", n.tasksJson)
                    .param("active", r.active() == null ? current.active() : r.active()).param("u", actor())
                    .param("t", tenant()).param("id", id).param("v", r.version()).update();
        } catch (DuplicateKeyException e) {
            throw duplicate();
        }
        return get(id);
    }

    /** The template to instantiate for an employee: the most specific ACTIVE one (empty = no template configured). */
    @HrTransactional(readOnly = true)
    public Optional<TemplateView> pick(String eventType, UUID legalEntityId, String employeeCategory) {
        List<Candidate> candidates = db.jdbc().sql("""
                        select id, legal_entity_id, employee_category_code from hr.checklist_template
                         where tenant_id = :t and event_type = :e and is_active""")
                .param("t", tenant()).param("e", eventType)
                .query((rs, n) -> new Candidate(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3))).list();
        return ChecklistRules.pick(candidates, legalEntityId, employeeCategory).flatMap(c -> find(c.id()));
    }

    /** Without the permission check, for the stream's own use (instantiation). */
    Optional<TemplateView> find(UUID id) {
        return db.jdbc().sql(SELECT + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query((rs, n) -> view(rs)).optional();
    }

    // ----------------------------------------------------------------------------------------------- helpers

    private record Normalised(String code, String eventType, String name, String category, String tasksJson) {
    }

    private Normalised normalise(TemplateRequest r) {
        String event = r.eventType() == null ? null : r.eventType().strip().toUpperCase(Locale.ROOT);
        if (event == null || !ChecklistRules.EVENT_TYPES.contains(event)) {
            throw ApiException.unprocessable("invalid-event-type", "The event is one of " + ChecklistRules.EVENT_TYPES);
        }
        String name = blank(r.name());
        if (name == null || name.length() > 200) {
            throw ApiException.unprocessable("invalid-name", "The name is required (at most 200 characters)");
        }
        String code = blank(r.code());
        code = code == null ? null : code.toUpperCase(Locale.ROOT);
        if (code != null && !code.matches("^[A-Z][A-Z0-9_]{1,39}$")) {
            throw ApiException.unprocessable("invalid-code", "The code has 2-40 letters, digits or _");
        }
        if (r.description() != null && r.description().length() > 2000) {
            throw ApiException.unprocessable("invalid-description", "The description has at most 2000 characters");
        }
        Parsed parsed = TaskDefinition.parse(r.tasks());
        if (!parsed.valid()) {
            throw ApiException.unprocessable("invalid-tasks", "Some tasks are invalid",
                    Map.of("problems", parsed.problems()));
        }
        String category = blank(r.employeeCategoryCode());
        return new Normalised(code, event, name, category,
                json.write(parsed.tasks().stream().map(TaskDefinition::toJson).toList()));
    }

    private static final String SELECT = """
            select id, code, event_type, legal_entity_id, employee_category_code, name, name_en, description,
                   task_definitions::text, is_active, updated_at, version
              from hr.checklist_template""";

    private TemplateView view(java.sql.ResultSet rs) throws java.sql.SQLException {
        List<TaskDefinition> tasks = TaskDefinition.parse(json.listOfMaps(rs.getString(9))).tasks();
        OffsetDateTime updated = rs.getObject(11, OffsetDateTime.class);
        return new TemplateView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                tasks, rs.getBoolean(10), updated == null ? null : updated.toInstant(), rs.getInt(12));
    }

    private void requireTenantWide(String permission) {
        if (!authz.hasPermission(permission)) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "forbidden",
                    "Missing permission " + permission);
        }
    }

    private static ApiException duplicate() {
        return ApiException.conflict("duplicate-template",
                "An active template already exists for this event, legal entity and employee category, or the code "
                        + "is taken");
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}
