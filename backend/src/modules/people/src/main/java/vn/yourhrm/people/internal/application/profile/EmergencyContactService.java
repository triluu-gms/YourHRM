package vn.yourhrm.people.internal.application.profile;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.PersonEvents.PersonalDataChanged;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.person.PersonSupport;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Emergency contacts (BR-PPL-018, Dev2 ppl-p2; {@code hr.emergency_contact}, P2 third-party data). Ordered by
 * {@code priority} (1 = call first, unique per person); optionally linked to a family member of the person. An
 * employee with a live employment keeps at least {@code hr.emergency_contact_min_count} contacts (default 1): the last
 * one cannot be removed and the completeness report lists who is missing. Free-text contacts kept during Phase 1 as
 * {@code hr.person_contact} rows of type OTHER can be converted into structured contacts (R2-19 plan B carry-over).
 * Changes publish {@code people.PersonalDataChanged} with the field name {@code emergency_contact} (no values, D7).
 */
@Service
public class EmergencyContactService {

    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 .()-]{6,20}$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    public record ContactData(String fullName, String relationshipCode, String phone, String altPhone, String email,
            String addressText, Integer priority, UUID familyMemberId) {
    }

    public record ContactView(UUID id, UUID personId, String fullName, String relationshipCode, String phone,
            String altPhone, String email, String addressText, int priority, UUID familyMemberId, int version) {
    }

    /** A Phase-1 free-text contact (person_contact OTHER) that may describe an emergency contact. */
    public record LegacyNote(UUID contactId, String text) {
    }

    /** An employee below the minimum (completeness report). */
    public record Missing(UUID personId, UUID employmentId, String employeeNo, String fullName, UUID legalEntityId,
            int contacts, int required) {
    }

    private final HrDb db;
    private final PersonSupport support;
    private final Settings settings;
    private final HrOutbox outbox;
    private final EmployeeAccess access;

    public EmergencyContactService(HrDb db, PersonSupport support, Settings settings, HrOutbox outbox,
            EmployeeAccess access) {
        this.access = access;
        this.db = db;
        this.support = support;
        this.settings = settings;
        this.outbox = outbox;
    }

    @HrTransactional(readOnly = true)
    public List<ContactView> list(UUID personId) {
        support.requirePerson(PeoplePermissions.EMPLOYEE_VIEW, personId);
        return rows(personId);
    }

    /** Without a permission check: the caller authorised (ESS self, approved change request). */
    @HrTransactional(readOnly = true)
    public List<ContactView> rows(UUID personId) {
        return db.jdbc().sql("select * from hr.emergency_contact where tenant_id = :t and person_id = :p order by priority")
                .param("t", support.tenant()).param("p", personId).query((rs, n) -> view(rs)).list();
    }

    @HrTransactional
    public ContactView add(UUID personId, ContactData data) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        return addTrusted(personId, data);
    }

    /** Adds without a permission check (ESS direct update / approved request / legacy conversion). */
    @HrTransactional
    public ContactView addTrusted(UUID personId, ContactData data) {
        support.lockPerson(personId);
        ContactData v = validate(personId, data);
        List<ContactView> current = rows(personId);
        if (current.size() >= 9) {
            throw ApiException.unprocessable("too-many-emergency-contacts", "At most 9 emergency contacts per person");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.emergency_contact (tenant_id, id, person_id, family_member_id, full_name,
                               relationship_code, phone, alt_phone, email, address_text, priority, created_by, updated_by)
                        values (:t, :id, :p, :fm, :name, :rel, :phone, :alt, :email, :addr, :prio, :a, :a)""")
                .param("t", support.tenant()).param("id", id).param("p", personId).param("fm", v.familyMemberId())
                .param("name", v.fullName()).param("rel", v.relationshipCode()).param("phone", v.phone())
                .param("alt", v.altPhone()).param("email", v.email()).param("addr", v.addressText())
                .param("prio", (short) (current.size() + 1)).param("a", support.actor()).update();
        if (v.priority() != null && v.priority() <= current.size()) {
            List<UUID> order = new ArrayList<>(current.stream().map(ContactView::id).toList());
            order.add(v.priority() - 1, id);
            reorder(personId, order);
        }
        publish(personId, "EMERGENCY_CONTACT_ADDED");
        return find(id);
    }

    @HrTransactional
    public ContactView change(UUID personId, UUID id, int version, ContactData data) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        return changeTrusted(personId, id, version, data);
    }

    @HrTransactional
    public ContactView changeTrusted(UUID personId, UUID id, int version, ContactData data) {
        support.lockPerson(personId);
        ContactView current = owned(personId, id);
        ContactData v = validate(personId, data);
        int updated = db.jdbc().sql("""
                        update hr.emergency_contact set full_name = :name, relationship_code = :rel, phone = :phone,
                               alt_phone = :alt, email = :email, address_text = :addr, family_member_id = :fm,
                               version = version + 1, updated_by = :a
                         where tenant_id = :t and id = :id and version = :v""")
                .param("name", v.fullName()).param("rel", v.relationshipCode()).param("phone", v.phone())
                .param("alt", v.altPhone()).param("email", v.email()).param("addr", v.addressText())
                .param("fm", v.familyMemberId()).param("a", support.actor())
                .param("t", support.tenant()).param("id", id).param("v", version).update();
        PersonSupport.requireUpdated(updated, "Emergency contact", id);
        if (v.priority() != null && v.priority() != current.priority()) {
            List<UUID> order = new ArrayList<>(rows(personId).stream().map(ContactView::id).toList());
            order.remove(id);
            order.add(Math.min(v.priority() - 1, order.size()), id);
            reorder(personId, order);
        }
        publish(personId, "EMERGENCY_CONTACT_CHANGED");
        return find(id);
    }

    @HrTransactional
    public void remove(UUID personId, UUID id) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        removeTrusted(personId, id);
    }

    @HrTransactional
    public void removeTrusted(UUID personId, UUID id) {
        support.lockPerson(personId);
        owned(personId, id);
        int count = rows(personId).size();
        int required = required(personId);
        if (count - 1 < required) {
            throw ApiException.unprocessable("emergency-contact-required", "An employee with a live employment keeps "
                    + "at least " + required + " emergency contact(s); add another one first");
        }
        db.jdbc().sql("delete from hr.emergency_contact where tenant_id = :t and id = :id")
                .param("t", support.tenant()).param("id", id).update();
        reorder(personId, rows(personId).stream().map(ContactView::id).toList());
        publish(personId, "EMERGENCY_CONTACT_REMOVED");
    }

    /** Free-text contacts of Phase 1 ({@code person_contact} OTHER) the HR may convert. */
    @HrTransactional(readOnly = true)
    public List<LegacyNote> legacyNotes(UUID personId) {
        support.requirePerson(PeoplePermissions.EMPLOYEE_VIEW, personId);
        return db.jdbc().sql("""
                        select id, contact_value from hr.person_contact where tenant_id = :t and person_id = :p
                           and contact_type = 'OTHER' order by created_at""")
                .param("t", support.tenant()).param("p", personId)
                .query((rs, n) -> new LegacyNote(rs.getObject(1, UUID.class), rs.getString(2))).list();
    }

    /** Converts a Phase-1 free-text contact into a structured emergency contact and removes the free text. */
    @HrTransactional
    public ContactView convertLegacy(UUID personId, UUID contactId, ContactData data) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        int removed = db.jdbc().sql("""
                        delete from hr.person_contact where tenant_id = :t and id = :id and person_id = :p
                           and contact_type = 'OTHER'""")
                .param("t", support.tenant()).param("id", contactId).param("p", personId).update();
        if (removed == 0) {
            throw ApiException.notFound("Free-text contact", contactId);
        }
        return addTrusted(personId, data);
    }

    /** Employees with a live employment below the minimum, in the caller's scope (completeness report). */
    @HrTransactional(readOnly = true)
    public List<Missing> missing(UUID legalEntityId) {
        LocalDate today = support.today();
        var scope = accessScope(today);
        return db.jdbc().sql("select e.person_id, e.id, e.employee_no, p.full_name, e.legal_entity_id, "
                        + "(select count(*) from hr.emergency_contact c where c.tenant_id = e.tenant_id "
                        + "and c.person_id = e.person_id) from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN
                        + " join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id"
                        + " where e.tenant_id = :t and e.status in ('ACTIVE','SUSPENDED')"
                        + " and (cast(:le as uuid) is null or e.legal_entity_id = :le) and " + scope.sql()
                        + " order by e.employee_no")
                .params(scope.params()).param("t", support.tenant()).param("le", legalEntityId).param("asOf", today)
                .query((rs, n) -> new Missing(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getInt(6),
                        minFor(rs.getObject(5, UUID.class), today)))
                .list().stream().filter(m -> m.contacts() < m.required()).toList();
    }

    private SqlFragment accessScope(LocalDate today) {
        return access.scope(PeoplePermissions.EMPLOYEE_VIEW, today, "s");
    }

    /** The minimum of the person: 0 without a live employment, else the setting of their employer. */
    int required(UUID personId) {
        List<UUID> les = db.jdbc().sql("""
                        select legal_entity_id from hr.employment where tenant_id = :t and person_id = :p
                           and status in ('ACTIVE','SUSPENDED')""")
                .param("t", support.tenant()).param("p", personId).query(UUID.class).list();
        LocalDate today = support.today();
        return les.stream().mapToInt(le -> minFor(le, today)).max().orElse(0);
    }

    private int minFor(UUID legalEntityId, LocalDate today) {
        return (int) settings.longValue(ProfileKeys.SETTING_EMERGENCY_MIN, new Settings.Scope(legalEntityId, null), today);
    }

    private ContactData validate(UUID personId, ContactData d) {
        if (d.fullName() == null || d.fullName().isBlank()) {
            throw ApiException.unprocessable("invalid-emergency-contact", "The contact's name is required");
        }
        String phone = phone(d.phone(), true);
        String alt = phone(d.altPhone(), false);
        String email = d.email() == null || d.email().isBlank() ? null : d.email().strip().toLowerCase(Locale.ROOT);
        if (email != null && !EMAIL.matcher(email).matches()) {
            throw ApiException.unprocessable("invalid-email", "The e-mail address is not valid");
        }
        if (d.priority() != null && (d.priority() < 1 || d.priority() > 9)) {
            throw ApiException.unprocessable("invalid-priority", "The priority is between 1 and 9");
        }
        if (d.familyMemberId() != null) {
            boolean own = db.jdbc().sql("""
                            select exists (select 1 from hr.family_member where tenant_id = :t and id = :m
                                              and person_id = :p)""")
                    .param("t", support.tenant()).param("m", d.familyMemberId()).param("p", personId)
                    .query(Boolean.class).single();
            if (!own) {
                throw ApiException.unprocessable("invalid-family-member", "The family member belongs to another person");
            }
        }
        return new ContactData(d.fullName().strip().replaceAll("\\s+", " "),
                support.code(ProfileKeys.CL_RELATIONSHIP, d.relationshipCode(), support.today()), phone, alt, email,
                d.addressText() == null || d.addressText().isBlank() ? null : d.addressText().strip(), d.priority(),
                d.familyMemberId());
    }

    private static String phone(String value, boolean required) {
        if (value == null || value.isBlank()) {
            if (required) {
                throw ApiException.unprocessable("invalid-phone", "The contact's phone number is required");
            }
            return null;
        }
        String v = value.strip();
        if (!PHONE.matcher(v).matches()) {
            throw ApiException.unprocessable("invalid-phone", "The phone number is not valid");
        }
        return v;
    }

    /**
     * Gives the contacts priorities 1..n in {@code order}. The unique (person, priority) key is checked row by row and
     * priorities are bounded to 1..9, so the rows are re-inserted with the same ids instead of renumbered in place.
     */
    private void reorder(UUID personId, List<UUID> order) {
        List<ContactView> rows = rows(personId);
        boolean same = true;
        for (int i = 0; i < order.size(); i++) {
            UUID id = order.get(i);
            int target = i + 1;
            same &= rows.stream().anyMatch(r -> r.id().equals(id) && r.priority() == target);
        }
        if (same) {
            return;
        }
        // the unique (person, priority) key is checked row by row: snapshot with the new order, delete, re-insert
        String snapshot = db.jdbc().sql("""
                        select jsonb_agg(to_jsonb(c) || jsonb_build_object('priority', x.ord, 'version', c.version + 1,
                                                                            'updated_by', cast(:a as uuid)))::text
                          from hr.emergency_contact c
                          join unnest(cast(:ids as uuid[])) with ordinality x(id, ord) on x.id = c.id
                         where c.tenant_id = :t and c.person_id = :p""")
                .param("t", support.tenant()).param("p", personId).param("a", support.actor())
                .param("ids", order.toArray(UUID[]::new)).query(String.class).single();
        db.jdbc().sql("delete from hr.emergency_contact where tenant_id = :t and person_id = :p")
                .param("t", support.tenant()).param("p", personId).update();
        db.jdbc().sql("""
                        insert into hr.emergency_contact
                        select * from jsonb_populate_recordset(null::hr.emergency_contact, cast(:rows as jsonb))""")
                .param("rows", snapshot).update();
    }

    private void publish(UUID personId, String reason) {
        outbox.publish(new PersonalDataChanged(support.tenant(), personId, support.today(),
                List.of("emergency_contact"), null, null, null, reason));
    }

    private ContactView owned(UUID personId, UUID id) {
        return db.jdbc().sql("select * from hr.emergency_contact where tenant_id = :t and id = :id and person_id = :p")
                .param("t", support.tenant()).param("id", id).param("p", personId).query((rs, n) -> view(rs))
                .optional().orElseThrow(() -> ApiException.notFound("Emergency contact", id));
    }

    private ContactView find(UUID id) {
        return db.jdbc().sql("select * from hr.emergency_contact where tenant_id = :t and id = :id")
                .param("t", support.tenant()).param("id", id).query((rs, n) -> view(rs)).single();
    }

    private static ContactView view(ResultSet rs) throws SQLException {
        return new ContactView(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getString("full_name"), rs.getString("relationship_code"), rs.getString("phone"),
                rs.getString("alt_phone"), rs.getString("email"), rs.getString("address_text"), rs.getInt("priority"),
                rs.getObject("family_member_id", UUID.class), rs.getInt("version"));
    }
}
