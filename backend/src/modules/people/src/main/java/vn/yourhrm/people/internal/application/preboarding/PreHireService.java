package vn.yourhrm.people.internal.application.preboarding;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.core.api.Documents.Upload;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.PreboardingStatusChanged;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.lifecycle.LifecycleDocuments;
import vn.yourhrm.people.internal.domain.preboarding.PreboardingCatalogue;
import vn.yourhrm.people.internal.domain.preboarding.PreboardingCatalogue.ItemState;
import vn.yourhrm.people.internal.domain.preboarding.PreboardingCatalogue.ItemType;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.PiiCipher;
import vn.yourhrm.people.internal.infra.PiiCipher.Sealed;
import vn.yourhrm.people.internal.infra.PiiCipher.Subject;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Pre-hire portal of DIRECT hires (BR-PPL-061). Hires from an offer ({@code hr.employment.rec_hire_id} set or source
 * REC_HANDOFF) are pre-boarded by Recruitment ({@code rec.preboarding_item}, candidate portal) and are refused here so the
 * new hire is never asked twice.
 * <ol>
 *   <li>{@link #prepare}: on a direct hire approved before its start date (hire hook) or on HR demand, the item list of
 *       {@link PreboardingCatalogue} is created (PREPARED) and HR is notified;</li>
 *   <li>{@link #issueLink}: HR gets a signed link (shown once) to hand over; re-issuing replaces the secret (OPEN);</li>
 *   <li>the new hire fills in the items and submits through {@link PreboardingPortalService} (SUBMITTED);</li>
 *   <li>HR verifies, rejects (back to the new hire) or waives each item; when every mandatory item is verified or
 *       waived the invitation is COMPLETED and verified mobile / personal e-mail are added to the person's contacts.</li>
 * </ol>
 * The link expires after {@code hr.preboarding_link_days}; a no-show (HireCancelled) cancels the invitation.
 */
@Service
public class PreHireService {

    static final DateTimeFormatter VN = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public record ItemView(UUID id, String code, String kind, boolean mandatory, String nameVi, String nameEn,
            String valueText, String valueLast4, boolean hasValue, UUID documentId, String status,
            String rejectionReason, Instant submittedAt, Instant reviewedAt, int version) {
    }

    public record InvitationView(UUID id, UUID employmentId, String employeeNo, String employeeName,
            UUID legalEntityId, LocalDate hireDate, String status, Instant issuedAt, Instant expiresAt,
            Instant lastUsedAt, Instant submittedAt, Instant completedAt, String closedReason, int mandatoryItems,
            int settledMandatoryItems, List<ItemView> items, int version) {
    }

    /** A link issued to HR: the token is shown once and never stored. */
    public record IssuedLink(InvitationView invitation, String token, String portalPath) {
    }

    /** What the portal needs of an invitation (read in the bound tenant). */
    record Invitation(UUID id, UUID employmentId, UUID personId, UUID legalEntityId, String status, byte[] secretSha256,
            Instant expiresAt, int idleSeconds, int version) {
    }

    private final HrDb db;
    private final HrOutbox outbox;
    private final EmployeeAccess access;
    private final PreboardingTokens tokens;
    private final PiiCipher cipher;
    private final Notifications notifications;
    private final Documents documents;
    private final Settings settings;
    private final BusinessClock clock;

    public PreHireService(HrDb db, HrOutbox outbox, EmployeeAccess access, PreboardingTokens tokens,
            PiiCipher cipher, Notifications notifications, Documents documents, Settings settings,
            BusinessClock clock) {
        this.db = db;
        this.outbox = outbox;
        this.access = access;
        this.tokens = tokens;
        this.cipher = cipher;
        this.notifications = notifications;
        this.documents = documents;
        this.settings = settings;
        this.clock = clock;
    }

    // ============================================================================================== HR side

    /**
     * Prepares the item list of a direct hire (idempotent: an existing live or completed invitation is kept). Returns
     * empty when the hire is pre-boarded by Recruitment, already started, or the feature is off ({@code auto}).
     */
    @HrTransactional
    public Optional<UUID> prepare(UUID employmentId, boolean auto) {
        LocalDate today = clock.today();
        Emp e = employment(employmentId);
        if (!auto) {
            access.require(PeoplePermissions.PREBOARDING_MANAGE, employmentId, today);
        }
        if (e.fromRecruitment()) {
            if (auto) {
                return Optional.empty();
            }
            throw ApiException.conflict("preboarding-by-recruitment",
                    "This hire comes from Recruitment: use the candidate pre-boarding of the hire hand-off");
        }
        if (!"PRE_HIRE".equals(e.status()) && !"ACTIVE".equals(e.status())) {
            if (auto) {
                return Optional.empty();
            }
            throw ApiException.conflict("employment-not-hiring", "The employment is " + e.status());
        }
        if (auto && (e.hireDate().isBefore(today)
                || !settings.booleanValue(PreboardingCatalogues.SETTING_ENABLED,
                        new Settings.Scope(e.legalEntityId(), null), today))) {
            return Optional.empty();
        }
        Optional<UUID> existing = db.jdbc().sql("""
                        select id from hr.preboarding_invitation
                         where tenant_id = :t and employment_id = :e and status <> 'CANCELLED'
                         order by created_at desc limit 1""")
                .param("t", tenant()).param("e", employmentId).query(UUID.class).optional();
        if (existing.isPresent()) {
            return existing;
        }
        UUID id = db.jdbc().sql("""
                        insert into hr.preboarding_invitation (tenant_id, employment_id, person_id, legal_entity_id,
                               status, created_by)
                        values (:t, :e, :p, :le, 'PREPARED', :u) returning id""")
                .param("t", tenant()).param("e", employmentId).param("p", e.personId()).param("le", e.legalEntityId())
                .param("u", actor()).query(UUID.class).single();
        for (ItemType it : PreboardingCatalogue.ITEMS) {
            db.jdbc().sql("""
                            insert into hr.preboarding_item (tenant_id, invitation_id, employment_id, item_code,
                                   value_kind, mandatory, created_by)
                            values (:t, :i, :e, :c, :k, :m, :u)""")
                    .param("t", tenant()).param("i", id).param("e", employmentId).param("c", it.code())
                    .param("k", it.kind()).param("m", it.mandatory()).param("u", actor()).update();
        }
        notifyHr(e, PreboardingCatalogues.EVENT_READY, "preboarding-ready:" + id);
        return Optional.of(id);
    }

    @HrTransactional(readOnly = true)
    public Optional<InvitationView> forEmployment(UUID employmentId) {
        access.require(PeoplePermissions.PREBOARDING_VIEW, employmentId, clock.today());
        return latestId(employmentId).map(this::load);
    }

    /** The invitations in the caller's scope (open first). */
    @HrTransactional(readOnly = true)
    public List<InvitationView> list(String status) {
        LocalDate today = clock.today();
        SqlFragment scope = access.scope(PeoplePermissions.PREBOARDING_VIEW, today, "sc");
        List<UUID> ids = db.jdbc().sql("""
                        select i.id
                          from""" + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + """
                          join hr.preboarding_invitation i on i.tenant_id = e.tenant_id and i.employment_id = e.id
                         where e.tenant_id = :t and (""" + scope.sql() + """
                           ) and (cast(:st as text) is null or i.status = :st)
                           and (i.status in ('PREPARED','OPEN','SUBMITTED') or i.updated_at > now() - interval '60 days')
                         order by case i.status when 'SUBMITTED' then 0 when 'OPEN' then 1 when 'PREPARED' then 2
                                  else 3 end, e.hire_date
                         limit 500""")
                .param("t", tenant()).param("asOf", today).param("st", status).params(scope.params())
                .query(UUID.class).list();
        return ids.stream().map(this::loadHead).toList();
    }

    /** Issues (or re-issues) the portal link; the previous link stops working. */
    @HrTransactional
    public IssuedLink issueLink(UUID employmentId) {
        LocalDate today = clock.today();
        access.require(PeoplePermissions.PREBOARDING_MANAGE, employmentId, today);
        UUID id = prepare(employmentId, false).orElseThrow();
        Invitation inv = invitation(id).orElseThrow();
        if (PreboardingCatalogue.COMPLETED.equals(inv.status())) {
            throw ApiException.conflict("preboarding-completed", "The pre-hire documents are already complete");
        }
        Emp e = employment(employmentId);
        long days = Math.max(1, settings.longValue(PreboardingCatalogues.SETTING_LINK_DAYS,
                new Settings.Scope(e.legalEntityId(), null), today));
        PreboardingTokens.Issued issued = tokens.issue(tenant(), id);
        Instant expires = clock.now().plus(Duration.ofDays(days));
        boolean firstOpen = PreboardingCatalogue.PREPARED.equals(inv.status())
                || PreboardingCatalogue.EXPIRED.equals(inv.status());
        db.jdbc().sql("""
                        update hr.preboarding_invitation
                           set secret_sha256 = :h, issued_at = now(), expires_at = :exp,
                               status = case when status = 'SUBMITTED' then 'SUBMITTED' else 'OPEN' end,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("h", issued.secretSha256()).param("exp", Timestamp.from(expires)).param("u", actor())
                .param("t", tenant()).param("id", id).update();
        if (firstOpen) {
            publish(id, PreboardingStatusChanged.OPENED);
        }
        return new IssuedLink(load(id), issued.token(), "/preboarding#" + issued.token());
    }

    /** HR stops the portal (the hire will bring the papers on day one). */
    @HrTransactional
    public InvitationView cancel(UUID employmentId, String reason) {
        access.require(PeoplePermissions.PREBOARDING_MANAGE, employmentId, clock.today());
        UUID id = latestId(employmentId).orElseThrow(() -> ApiException.notFound("Pre-hire portal", employmentId));
        if (!close(id, PreboardingCatalogue.CANCELLED, reason == null ? "Cancelled by HR" : reason)) {
            throw ApiException.conflict("preboarding-closed", "The pre-hire portal is already closed");
        }
        return load(id);
    }

    /** No-show / hire cancelled: closes the live invitation of the employment, if any (hire hook). */
    @HrTransactional
    public void cancelFor(UUID employmentId, String reason) {
        db.jdbc().sql("""
                        select id from hr.preboarding_invitation where tenant_id = :t and employment_id = :e
                           and status in ('PREPARED','OPEN','SUBMITTED')""")
                .param("t", tenant()).param("e", employmentId).query(UUID.class).list()
                .forEach(id -> close(id, PreboardingCatalogue.CANCELLED, reason));
    }

    @HrTransactional
    public InvitationView verify(UUID itemId, int version) {
        return review(itemId, version, PreboardingCatalogue.VERIFIED, null);
    }

    @HrTransactional
    public InvitationView reject(UUID itemId, int version, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A rejection needs a reason the new hire can act on");
        }
        return review(itemId, version, PreboardingCatalogue.REJECTED, reason.strip());
    }

    @HrTransactional
    public InvitationView waive(UUID itemId, int version, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A waiver needs a reason");
        }
        return review(itemId, version, PreboardingCatalogue.WAIVED, reason.strip());
    }

    /** The P3 value of an item for HR (audited by the row audit of the read purpose). */
    @HrTransactional(readOnly = true)
    public String reveal(UUID itemId) {
        ItemRow i = item(itemId);
        access.require(PeoplePermissions.PREBOARDING_MANAGE, i.employmentId(), clock.today());
        if (i.valueEnc() == null) {
            return i.valueText();
        }
        Invitation inv = invitation(i.invitationId()).orElseThrow();
        return cipher.decrypt(Subject.person(tenant(), inv.personId()), "preboarding_value", i.valueEnc(),
                i.keyVersion());
    }

    /** Daily: open links past their expiry become EXPIRED (HR may issue a new one). */
    @HrTransactional
    public Map<String, Object> expire(LocalDate today) {
        List<UUID> ids = db.jdbc().sql("""
                        select id from hr.preboarding_invitation where tenant_id = :t and status = 'OPEN'
                           and expires_at < now()""")
                .param("t", tenant()).query(UUID.class).list();
        ids.forEach(id -> close(id, PreboardingCatalogue.EXPIRED, "Link expired"));
        return Map.of("expired", ids.size());
    }

    // ============================================================================================== portal side

    /** Loads a live invitation for the portal after the token signature was verified; null when unknown. */
    Optional<Invitation> invitation(UUID id) {
        return db.jdbc().sql("""
                        select id, employment_id, person_id, legal_entity_id, status, secret_sha256, expires_at,
                               idle_seconds, version
                          from hr.preboarding_invitation where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id)
                .query((rs, n) -> new Invitation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getString(5), rs.getBytes(6),
                        instant(rs, 7), rs.getInt(8), rs.getInt(9)))
                .optional();
    }

    void touch(UUID id) {
        db.jdbc().sql("""
                        update hr.preboarding_invitation set last_used_at = now(), use_count = use_count + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).update();
    }

    /** Stores a typed value (TEXT / SENSITIVE) or the consent of an item. */
    void portalValue(Invitation inv, String code, String value, Boolean consent) {
        ItemType type = PreboardingCatalogue.find(code)
                .orElseThrow(() -> ApiException.notFound("Pre-hire item", code));
        ItemRow row = portalItem(inv, code);
        switch (type.kind()) {
            case PreboardingCatalogue.TEXT -> {
                String v = PreboardingCatalogue.validate(type, value);
                db.jdbc().sql("""
                                update hr.preboarding_item set value_text = :v, value_last4 = null,
                                       status = 'SUBMITTED', submitted_at = now(), rejection_reason = null,
                                       version = version + 1 where tenant_id = :t and id = :id""")
                        .param("v", v).param("t", tenant()).param("id", row.id()).update();
            }
            case PreboardingCatalogue.SENSITIVE -> {
                String v = PreboardingCatalogue.validate(type, value);
                Sealed s = cipher.encrypt(Subject.person(tenant(), inv.personId()), "preboarding_value", v);
                db.jdbc().sql("""
                                update hr.preboarding_item set value_enc = :enc, subject_key_version = :kv,
                                       value_last4 = :l4, value_text = null, status = 'SUBMITTED',
                                       submitted_at = now(), rejection_reason = null, version = version + 1
                                 where tenant_id = :t and id = :id""")
                        .param("enc", s.ciphertext()).param("kv", s.keyVersion()).param("l4", PiiCipher.last4(v))
                        .param("t", tenant()).param("id", row.id()).update();
            }
            case PreboardingCatalogue.CONSENT -> {
                if (!Boolean.TRUE.equals(consent)) {
                    throw new IllegalArgumentException("Tick the acknowledgement to continue");
                }
                db.jdbc().sql("""
                                update hr.preboarding_item set value_text = 'ACKNOWLEDGED', status = 'SUBMITTED',
                                       submitted_at = now(), rejection_reason = null, version = version + 1
                                 where tenant_id = :t and id = :id""")
                        .param("t", tenant()).param("id", row.id()).update();
            }
            default -> throw new IllegalArgumentException("Upload a file for " + code);
        }
    }

    /** Stores a file of a DOCUMENT item in Core's document service. */
    void portalDocument(Invitation inv, String code, String fileName, String mediaType, byte[] content) {
        ItemType type = PreboardingCatalogue.find(code)
                .orElseThrow(() -> ApiException.notFound("Pre-hire item", code));
        if (!PreboardingCatalogue.DOCUMENT.equals(type.kind())) {
            throw new IllegalArgumentException(code + " takes a typed value, not a file");
        }
        ItemRow row = portalItem(inv, code);
        DocumentView doc = documents.trustedUpload(new Upload(LifecycleDocuments.DOC_PREBOARDING, row.id(),
                inv.legalEntityId(), inv.personId(), type.nameVi(), null, fileName, mediaType, content));
        db.jdbc().sql("""
                        update hr.preboarding_item set document_id = :d, status = 'SUBMITTED', submitted_at = now(),
                               rejection_reason = null, version = version + 1 where tenant_id = :t and id = :id""")
                .param("d", doc.id()).param("t", tenant()).param("id", row.id()).update();
    }

    /** The new hire submits: every mandatory item must be given. */
    void portalSubmit(Invitation inv) {
        List<String> missing = PreboardingCatalogue.missingForSubmit(states(inv.id()));
        if (!missing.isEmpty()) {
            throw ApiException.unprocessable("preboarding-incomplete", "Still missing: " + String.join(", ", missing));
        }
        if (PreboardingCatalogue.SUBMITTED.equals(inv.status())) {
            return;
        }
        db.jdbc().sql("""
                        update hr.preboarding_invitation set status = 'SUBMITTED', submitted_at = now(),
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", inv.id()).update();
        publish(inv.id(), PreboardingStatusChanged.SUBMITTED);
        notifyHr(employment(inv.employmentId()), PreboardingCatalogues.EVENT_SUBMITTED,
                "preboarding-submitted:" + inv.id() + ":" + clock.now().getEpochSecond() / 3600);
    }

    /** What the new hire sees: own values only, no HR notes beyond the rejection reason. */
    InvitationView portalView(UUID id) {
        return load(id);
    }

    // ============================================================================================== internals

    private InvitationView review(UUID itemId, int version, String status, String reason) {
        ItemRow i = item(itemId);
        access.require(PeoplePermissions.PREBOARDING_MANAGE, i.employmentId(), clock.today());
        if (i.version() != version) {
            throw ApiException.conflict("stale-version", "The record was changed by someone else; reload it");
        }
        Invitation inv = invitation(i.invitationId()).orElseThrow();
        if (!PreboardingCatalogue.portalOpen(inv.status()) && !PreboardingCatalogue.PREPARED.equals(inv.status())) {
            throw ApiException.conflict("preboarding-closed", "The pre-hire portal is " + inv.status());
        }
        if (PreboardingCatalogue.VERIFIED.equals(status) && !"SUBMITTED".equals(i.status())) {
            throw ApiException.conflict("item-not-submitted", "Only a submitted item can be verified");
        }
        db.jdbc().sql("""
                        update hr.preboarding_item set status = :s, rejection_reason = :r, reviewed_by = :u,
                               reviewed_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("r", reason).param("u", actor()).param("t", tenant()).param("id", itemId)
                .update();
        if (PreboardingCatalogue.REJECTED.equals(status) && PreboardingCatalogue.SUBMITTED.equals(inv.status())) {
            // back to the new hire, as long as the link is valid
            db.jdbc().sql("""
                            update hr.preboarding_invitation set status = 'OPEN', submitted_at = null,
                                   version = version + 1 where tenant_id = :t and id = :id""")
                    .param("t", tenant()).param("id", inv.id()).update();
        }
        if (PreboardingCatalogue.complete(states(inv.id()))) {
            db.jdbc().sql("""
                            update hr.preboarding_invitation set status = 'COMPLETED', completed_at = now(),
                                   secret_sha256 = null, updated_by = :u, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("u", actor()).param("t", tenant()).param("id", inv.id()).update();
            applyContacts(inv);
            publish(inv.id(), PreboardingStatusChanged.COMPLETED);
        }
        return load(inv.id());
    }

    /**
     * Copies a verified mobile / personal e-mail into {@code hr.person_contact} when the person has no primary contact
     * of that type yet (HR's record wins). Other values stay on the item for HR to use.
     */
    private void applyContacts(Invitation inv) {
        Map<String, String> map = Map.of("MOBILE", "MOBILE", "PERSONAL_EMAIL", "PERSONAL_EMAIL");
        db.jdbc().sql("""
                        select item_code, value_text from hr.preboarding_item
                         where tenant_id = :t and invitation_id = :i and status = 'VERIFIED'
                           and item_code in ('MOBILE','PERSONAL_EMAIL') and value_text is not null""")
                .param("t", tenant()).param("i", inv.id())
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2))).list()
                .forEach(en -> db.jdbc().sql("""
                                insert into hr.person_contact (tenant_id, person_id, contact_type, contact_value,
                                       is_primary, is_verified, verified_at, source, created_by)
                                select :t, :p, :ct, :v, true, true, now(), 'APP', :u
                                 where not exists (select 1 from hr.person_contact c where c.tenant_id = :t
                                                      and c.person_id = :p and c.contact_type = :ct and c.is_primary)""")
                        .param("t", tenant()).param("p", inv.personId()).param("ct", map.get(en.getKey()))
                        .param("v", en.getValue()).param("u", actor()).update());
    }

    private boolean close(UUID id, String status, String reason) {
        int n = db.jdbc().sql("""
                        update hr.preboarding_invitation set status = :s, closed_reason = :r, secret_sha256 = case
                               when :s = 'EXPIRED' then secret_sha256 else null end, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and status in ('PREPARED','OPEN','SUBMITTED')""")
                .param("s", status).param("r", reason).param("u", actor()).param("t", tenant()).param("id", id)
                .update();
        if (n > 0) {
            publish(id, PreboardingCatalogue.EXPIRED.equals(status) ? PreboardingStatusChanged.EXPIRED
                    : PreboardingStatusChanged.CANCELLED);
        }
        return n > 0;
    }

    private ItemRow portalItem(Invitation inv, String code) {
        ItemRow row = db.jdbc().sql(ITEM_SQL + " where tenant_id = :t and invitation_id = :i and item_code = :c")
                .param("t", tenant()).param("i", inv.id()).param("c", code).query(PreHireService::itemRow)
                .optional().orElseThrow(() -> ApiException.notFound("Pre-hire item", code));
        if (!PreboardingCatalogue.editable(row.status())) {
            throw ApiException.conflict("item-locked", "HR already settled this item");
        }
        return row;
    }

    private record ItemRow(UUID id, UUID invitationId, UUID employmentId, String code, String status,
            String valueText, byte[] valueEnc, int keyVersion, int version) {
    }

    private static final String ITEM_SQL = """
            select id, invitation_id, employment_id, item_code, status, value_text, value_enc,
                   coalesce(subject_key_version, 0), version from hr.preboarding_item""";

    private static ItemRow itemRow(ResultSet rs, int n) throws SQLException {
        return new ItemRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getBytes(7), rs.getInt(8), rs.getInt(9));
    }

    private ItemRow item(UUID itemId) {
        return db.jdbc().sql(ITEM_SQL + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", itemId)
                .query(PreHireService::itemRow).optional()
                .orElseThrow(() -> ApiException.notFound("Pre-hire item", itemId));
    }

    private List<ItemState> states(UUID invitationId) {
        return db.jdbc().sql("""
                        select item_code, mandatory, status from hr.preboarding_item
                         where tenant_id = :t and invitation_id = :i""")
                .param("t", tenant()).param("i", invitationId)
                .query((rs, n) -> new ItemState(rs.getString(1), rs.getBoolean(2), rs.getString(3))).list();
    }

    private Optional<UUID> latestId(UUID employmentId) {
        return db.jdbc().sql("""
                        select id from hr.preboarding_invitation where tenant_id = :t and employment_id = :e
                         order by case when status in ('PREPARED','OPEN','SUBMITTED','COMPLETED') then 0 else 1 end,
                                  created_at desc limit 1""")
                .param("t", tenant()).param("e", employmentId).query(UUID.class).optional();
    }

    private InvitationView loadHead(UUID id) {
        InvitationView v = load(id);
        return new InvitationView(v.id(), v.employmentId(), v.employeeNo(), v.employeeName(), v.legalEntityId(),
                v.hireDate(), v.status(), v.issuedAt(), v.expiresAt(), v.lastUsedAt(), v.submittedAt(),
                v.completedAt(), v.closedReason(), v.mandatoryItems(), v.settledMandatoryItems(), List.of(),
                v.version());
    }

    private InvitationView load(UUID id) {
        List<ItemView> items = db.jdbc().sql("""
                        select id, item_code, value_kind, mandatory, value_text, value_last4, value_enc is not null,
                               document_id, status, rejection_reason, submitted_at, reviewed_at, version
                          from hr.preboarding_item where tenant_id = :t and invitation_id = :i""")
                .param("t", tenant()).param("i", id)
                .query((rs, n) -> {
                    String code = rs.getString(2);
                    ItemType type = PreboardingCatalogue.find(code).orElse(new ItemType(code, rs.getString(3),
                            rs.getBoolean(4), code, code));
                    boolean has = rs.getString(5) != null || rs.getBoolean(7) || rs.getObject(8) != null;
                    return new ItemView(rs.getObject(1, UUID.class), code, rs.getString(3), rs.getBoolean(4),
                            type.nameVi(), type.nameEn(), rs.getString(5), rs.getString(6), has,
                            rs.getObject(8, UUID.class), rs.getString(9), rs.getString(10), instant(rs, 11),
                            instant(rs, 12), rs.getInt(13));
                }).list();
        Map<String, Integer> order = new LinkedHashMap<>();
        for (int k = 0; k < PreboardingCatalogue.ITEMS.size(); k++) {
            order.put(PreboardingCatalogue.ITEMS.get(k).code(), k);
        }
        items = new ArrayList<>(items);
        items.sort((a, b) -> Integer.compare(order.getOrDefault(a.code(), 99), order.getOrDefault(b.code(), 99)));
        int mandatory = (int) items.stream().filter(ItemView::mandatory).count();
        int settled = (int) items.stream().filter(ItemView::mandatory)
                .filter(i -> "VERIFIED".equals(i.status()) || "WAIVED".equals(i.status())).count();
        List<ItemView> finalItems = List.copyOf(items);
        return db.jdbc().sql("""
                        select i.id, i.employment_id, e.employee_no, p.full_name, i.legal_entity_id, e.hire_date,
                               i.status, i.issued_at, i.expires_at, i.last_used_at, i.submitted_at, i.completed_at,
                               i.closed_reason, i.version
                          from hr.preboarding_invitation i
                          join hr.employment e on e.tenant_id = i.tenant_id and e.id = i.employment_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where i.tenant_id = :t and i.id = :id""")
                .param("t", tenant()).param("id", id)
                .query((rs, n) -> new InvitationView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class),
                        rs.getObject(6, LocalDate.class), rs.getString(7), instant(rs, 8), instant(rs, 9),
                        instant(rs, 10), instant(rs, 11), instant(rs, 12), rs.getString(13), mandatory, settled,
                        finalItems, rs.getInt(14)))
                .single();
    }

    private void publish(UUID id, String status) {
        InvitationView v = load(id);
        Invitation inv = invitation(id).orElseThrow();
        outbox.publish(new PreboardingStatusChanged(tenant(), v.legalEntityId(), inv.personId(), v.employmentId(),
                clock.today(), id, status, v.mandatoryItems(), v.settledMandatoryItems()));
    }

    private void notifyHr(Emp e, String event, String dedupeKey) {
        Optional<AuthorizationTarget.Employee> target = access.target(e.id(), clock.today());
        if (target.isEmpty()) {
            return;
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("employeeNo", e.employeeNo());
        payload.put("hireDate", VN.format(e.hireDate()));
        notifications.send(new SendRequest(event, "hr",
                new Recipients(java.util.Set.of(),
                        List.of(Audience.permission(PeoplePermissions.PREBOARDING_MANAGE, target.get()))),
                payload, "hr.employment", e.id(), "/people/preboarding/" + e.id(), dedupeKey, null));
    }

    private record Emp(UUID id, UUID personId, UUID legalEntityId, String employeeNo, LocalDate hireDate,
            String status, boolean fromRecruitment) {
    }

    private Emp employment(UUID employmentId) {
        return db.jdbc().sql("""
                        select e.id, e.person_id, e.legal_entity_id, e.employee_no, e.hire_date, e.status,
                               (e.rec_hire_id is not null or e.source = 'REC_HANDOFF' or p.source = 'REC_HANDOFF')
                          from hr.employment e join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where e.tenant_id = :t and e.id = :id""")
                .param("t", tenant()).param("id", employmentId)
                .query((rs, n) -> new Emp(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getObject(5, LocalDate.class),
                        rs.getString(6), rs.getBoolean(7)))
                .optional().orElseThrow(() -> ApiException.notFound("Employment", employmentId));
    }

    private static Instant instant(ResultSet rs, int col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}
