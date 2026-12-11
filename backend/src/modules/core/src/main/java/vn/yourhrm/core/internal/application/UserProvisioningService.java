package vn.yourhrm.core.internal.application;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.CoreEvents.UserStatusChanged;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.core.internal.domain.UserAccount;
import vn.yourhrm.core.internal.domain.UserStatus;
import vn.yourhrm.core.internal.infra.UserAccountRepository;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.spi.WorkEmails;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * People-driven user lifecycle (BR-CORE-030, P-04, US-CORE-031/032; C-07, C-08). Core only reacts to People events
 * (R2-02 §5 #9); the bus consumer {@code core.UserLifecycle} calls the {@code on*} methods inside its inbox, and the
 * scheduled job calls {@link #applyDueRevocations} and {@link #retireFormerEmployees}. One person has one user per
 * tenant; {@code core.user_employment} keeps the employments it was provisioned from and the access plan of each.
 *
 * <ul>
 *   <li>{@code people.EmployeeHired}: if {@code core.auto_create_user} is on for the legal entity on the hire date, or
 *       the person already has a user (rehire / concurrent hire), the user is created or re-used. A preview (hire
 *       approved before its date) creates the user INVITED (no sign-in); the final event on the hire date makes it
 *       ACTIVE and publishes {@code core.UserStatusChanged(ACTIVE)}, so SaaS sets up the identity. The ESS role is
 *       derived from the employment link and status, never granted (BR-CORE-033). Login = the work e-mail (People's
 *       {@link WorkEmails}), else the employee number.</li>
 *   <li>{@code people.HireCancelled}: the pre-hire link is cancelled; an INVITED user with nothing else live is
 *       deactivated.</li>
 *   <li>{@code people.TerminationScheduled}: the employment's access ends at {@code accessRevocationAt} (default 23:59
 *       of the last working day). When it is due and no other employment of the user is live, open workflow tasks
 *       are handed over ({@link WorkflowEngine#handOverTasksOf}), the user becomes FORMER_EMPLOYEE (SaaS ends the
 *       sessions on the {@code core.UserStatusChanged}), and after {@code core.former_employee_access_days} it is
 *       DEACTIVATED.</li>
 *   <li>{@code people.TerminationCancelled}: the plan is dropped; access already revoked is restored.</li>
 *   <li>{@code people.EmployeeTerminated}: safety net, revokes a plan that is due but was not applied yet.</li>
 * </ul>
 */
@Service
public class UserProvisioningService {

    private static final Logger log = LoggerFactory.getLogger(UserProvisioningService.class);
    private static final String HANDOVER_REASON = "access ended with the employment (P-04)";

    /** The fields of {@code people.EmployeeHired} Core uses (parsed from the bus payload, never People's class). */
    public record Hire(UUID eventId, UUID legalEntityId, UUID personId, UUID employmentId, boolean preview,
            String hireType, String employeeNo, String fullName, LocalDate hireDate, UUID previousEmploymentId) {
    }

    /** {@code people.TerminationScheduled}: when access of the employment ends. */
    public record Termination(UUID eventId, UUID employmentId, LocalDate terminationDate, LocalDate lastWorkingDate,
            LocalDate accessRevocationDate, Instant accessRevocationAt) {
    }

    /** One row of the "upcoming accounts" and "scheduled revocations" screen (US-CORE-031/032). */
    public record PlannedAccount(UUID userAccountId, String login, String displayName, String email,
            UserStatus userStatus, UUID employmentId, UUID personId, UUID legalEntityId, String legalEntityCode,
            String hireType, LocalDate hireDate, String linkStatus, Instant accessRevocationAt,
            LocalDate terminationDate, Instant updatedAt) {
    }

    private final JdbcClient jdbc;
    private final UserAccountRepository users;
    private final Settings settings;
    private final ObjectProvider<WorkEmails> workEmails;
    private final WorkflowEngine workflow;
    private final AuthorizationService authz;
    private final ApplicationEventPublisher events;
    private final BusinessClock clock;

    public UserProvisioningService(JdbcClient jdbc, UserAccountRepository users, Settings settings,
            ObjectProvider<WorkEmails> workEmails, WorkflowEngine workflow, AuthorizationService authz,
            ApplicationEventPublisher events, BusinessClock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.settings = settings;
        this.workEmails = workEmails;
        this.workflow = workflow;
        this.authz = authz;
        this.events = events;
        this.clock = clock;
    }

    // ------------------------------------------------------------------------------------------------ hire

    /** @return true when a user or link was created or changed */
    @Transactional
    public boolean onHired(Hire h) {
        UUID tenant = tenant();
        Instant now = clock.now();
        Optional<Link> existingLink = link(h.employmentId());
        Optional<UserAccount> user = existingLink.map(l -> load(l.userAccountId()))
                .or(() -> findUserOfPerson(h.personId(), h.previousEmploymentId()));
        boolean autoCreate = settings.booleanValue(CoreSettings.AUTO_CREATE_USER,
                new Settings.Scope(h.legalEntityId(), null), h.hireDate());
        if (user.isEmpty() && !autoCreate) {
            log.info("Hire of employment {}: no user created (core.auto_create_user is off)", h.employmentId());
            return false;
        }
        Optional<String> workEmail = workEmail(h.personId());
        if (user.isEmpty()) {
            user = workEmail.flatMap(this::unlinkedUserWithEmail);
        }
        boolean preview = h.preview() && !"ACTIVE".equals(existingLink.map(Link::status).orElse(null));
        String linkStatus = preview ? "PREVIEW" : "ACTIVE";
        UserAccount u;
        boolean created = false;
        if (user.isEmpty()) {
            String login = chooseLogin(workEmail.orElse(null), h.employeeNo());
            u = UserAccount.create(tenant, Ids.newId(), login, "vi-VN", null, now);
            u.updateProfile(h.fullName(), workEmail.orElse(null), null, "vi-VN", null, h.employmentId(),
                    h.personId(), null, null, now);
            if (preview) {
                u.invite(null, now);
            }
            created = true;
        } else {
            u = user.get();
            // the self-service scope follows the new employment once it starts (a former employee keeps the old
            // one until then); a concurrent hire keeps the user's current employment
            if (u.getPersonId() == null || u.getEmploymentId() == null
                    || (!preview && !hasLiveLink(u.getId(), h.employmentId()))) {
                u.linkEmployment(h.employmentId(), h.personId(), null, now);
            }
            if (u.getDisplayName() == null && h.fullName() != null) {
                u.updateProfile(h.fullName(), u.getEmail() == null ? workEmail.orElse(null) : u.getEmail(),
                        u.getMobile(), u.getLocale(), u.getIdentityId(), u.getEmploymentId(), u.getPersonId(),
                        u.getExpiresAt(), null, now);
            }
        }
        UserStatus before = created ? null : u.getStatus();
        if (!preview && u.getStatus() != UserStatus.ACTIVE) {
            u.activate(null, now);   // final hire event: ACTIVE (a rehire re-activates the same user, P-04 step 6)
        }
        users.saveAndFlush(u);
        upsertLink(u.getId(), h, linkStatus);
        if (created || before != u.getStatus()) {
            publish(u);
        }
        log.info("Hire of employment {} ({}, preview={}): user {} {}", h.employmentId(), h.hireType(), h.preview(),
                u.getId(), u.getStatus());
        return true;
    }

    /** {@code people.HireCancelled}: drop the pre-hire link; an INVITED user with nothing else live is deactivated. */
    @Transactional
    public boolean onHireCancelled(UUID eventId, UUID employmentId) {
        Optional<Link> link = link(employmentId);
        if (link.isEmpty() || "CANCELLED".equals(link.get().status()) || "ENDED".equals(link.get().status())) {
            return false;
        }
        jdbc.sql("""
                        update core.user_employment set status = 'CANCELLED', access_revocation_at = null,
                               source_event_id = :e, version = version + 1
                         where tenant_id = :t and employment_id = :emp""")
                .param("e", eventId).param("t", tenant()).param("emp", employmentId).update();
        UserAccount u = load(link.get().userAccountId());
        if (u.getStatus() == UserStatus.INVITED && liveLinks(u.getId()).isEmpty()) {
            u.deactivate(null, clock.now());
            users.saveAndFlush(u);
            publish(u);
        }
        return true;
    }

    // ------------------------------------------------------------------------------------------------ separation

    /** {@code people.TerminationScheduled}: plan the revocation; a plan already due is applied at once. */
    @Transactional
    public boolean onTerminationScheduled(Termination t) {
        Optional<Link> link = link(t.employmentId());
        if (link.isEmpty() || "CANCELLED".equals(link.get().status())) {
            return false;
        }
        Instant at = revocationInstant(t);
        jdbc.sql("""
                        update core.user_employment set access_revocation_at = :at, termination_date = :td,
                               source_event_id = :e, version = version + 1
                         where tenant_id = :t and employment_id = :emp""")
                .param("at", Timestamp.from(at)).param("td", t.terminationDate()).param("e", t.eventId())
                .param("t", tenant()).param("emp", t.employmentId()).update();
        if (!at.isAfter(clock.now()) && !"ENDED".equals(link.get().status())) {
            revoke(t.employmentId());
        }
        return true;
    }

    /** {@code people.TerminationCancelled}: the plan is dropped and revoked access restored. */
    @Transactional
    public boolean onTerminationCancelled(UUID eventId, UUID employmentId) {
        Optional<Link> link = link(employmentId);
        if (link.isEmpty() || "CANCELLED".equals(link.get().status())) {
            return false;
        }
        boolean wasEnded = "ENDED".equals(link.get().status());
        jdbc.sql("""
                        update core.user_employment
                           set access_revocation_at = null, termination_date = null, source_event_id = :e,
                               status = case when status = 'ENDED' then 'ACTIVE' else status end,
                               ended_at = case when status = 'ENDED' then null else ended_at end,
                               version = version + 1
                         where tenant_id = :t and employment_id = :emp""")
                .param("e", eventId).param("t", tenant()).param("emp", employmentId).update();
        if (wasEnded) {
            UserAccount u = load(link.get().userAccountId());
            Instant now = clock.now();
            boolean changed = false;
            if (u.getStatus() == UserStatus.FORMER_EMPLOYEE || u.getStatus() == UserStatus.DEACTIVATED) {
                u.activate(null, now);
                changed = true;
            }
            if (!employmentId.equals(u.getEmploymentId())) {
                u.linkEmployment(employmentId, link.get().personId(), null, now);
            }
            users.saveAndFlush(u);
            if (changed) {
                publish(u);
            }
        }
        return true;
    }

    /** {@code people.EmployeeTerminated}: a due plan that was not applied yet (e.g. job not run) is applied now. */
    @Transactional
    public boolean onEmployeeTerminated(UUID eventId, UUID employmentId, LocalDate accessRevocationDate,
            LocalDate terminationDate) {
        Optional<Link> link = link(employmentId);
        if (link.isEmpty() || !List.of("ACTIVE", "PREVIEW").contains(link.get().status())) {
            return false;
        }
        if (link.get().accessRevocationAt() == null) {
            LocalDate d = accessRevocationDate != null ? accessRevocationDate : terminationDate;
            Instant at = endOfDay(d == null ? clock.today() : d);
            jdbc.sql("""
                            update core.user_employment set access_revocation_at = :at, termination_date = :td,
                                   source_event_id = :e, version = version + 1
                             where tenant_id = :t and employment_id = :emp""")
                    .param("at", Timestamp.from(at)).param("td", terminationDate).param("e", eventId)
                    .param("t", tenant()).param("emp", employmentId).update();
            if (at.isAfter(clock.now())) {
                return true;
            }
        } else if (link.get().accessRevocationAt().isAfter(clock.now())) {
            return false;
        }
        revoke(employmentId);
        return true;
    }

    // ------------------------------------------------------------------------------------------------ scheduled

    /** Every employment whose access plan is due ends now (NFR-CORE-015: idempotent, re-runnable). */
    @Transactional
    public int applyDueRevocations() {
        List<UUID> due = jdbc.sql("""
                        select employment_id from core.user_employment
                         where tenant_id = :t and status in ('PREVIEW','ACTIVE') and access_revocation_at <= :now
                         order by access_revocation_at""")
                .param("t", tenant()).param("now", Timestamp.from(clock.now())).query(UUID.class).list();
        due.forEach(this::revoke);
        return due.size();
    }

    /** FORMER_EMPLOYEE users past the tenant's window ({@code core.former_employee_access_days}) are deactivated. */
    @Transactional
    public int retireFormerEmployees() {
        long days = settings.longValue(CoreSettings.FORMER_EMPLOYEE_ACCESS_DAYS, Settings.Scope.tenant(),
                clock.today());
        Instant cutoff = clock.now().minus(java.time.Duration.ofDays(days));
        List<UUID> ids = jdbc.sql("""
                        select id from core.user_account where tenant_id = :t and status = 'FORMER_EMPLOYEE'
                           and access_revoked_at <= :cutoff""")
                .param("t", tenant()).param("cutoff", Timestamp.from(cutoff)).query(UUID.class).list();
        Instant now = clock.now();
        for (UUID id : ids) {
            UserAccount u = load(id);
            u.deactivate(null, now);
            users.saveAndFlush(u);
            publish(u);
        }
        return ids.size();
    }

    // ------------------------------------------------------------------------------------------------ screen

    /**
     * Accounts prepared before the hire date (link PREVIEW) and employments with a planned access revocation
     * (US-CORE-031/032 preview screen): {@code core.user.view} with tenant-wide scope (user accounts are tenant-wide).
     */
    @Transactional(readOnly = true)
    public List<PlannedAccount> planned(String kind) {
        if (!authz.hasTenantWidePermission(CorePermissions.USER_VIEW)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "tenant-scope-required",
                    "Planned user accounts need core.user.view for the whole tenant");
        }
        String where = switch (kind == null ? "UPCOMING" : kind) {
            case "UPCOMING" -> "ue.status = 'PREVIEW'";
            case "REVOCATIONS" -> "ue.status in ('PREVIEW','ACTIVE') and ue.access_revocation_at is not null";
            case "RECENT" -> "ue.updated_at >= now() - interval '30 days'";
            default -> throw ApiException.unprocessable("invalid-kind", "kind is UPCOMING, REVOCATIONS or RECENT");
        };
        return jdbc.sql("""
                        select u.id, u.login, u.display_name, u.email, u.status as user_status, ue.employment_id,
                               ue.person_id, ue.legal_entity_id, le.code as le_code, ue.hire_type, ue.hire_date,
                               ue.status as link_status, ue.access_revocation_at, ue.termination_date, ue.updated_at
                          from core.user_employment ue
                          join core.user_account u on u.tenant_id = ue.tenant_id and u.id = ue.user_account_id
                          join core.legal_entity le on le.tenant_id = ue.tenant_id and le.id = ue.legal_entity_id
                         where ue.tenant_id = :t""" + " and (" + where + ")\n" + """
                          order by coalesce(ue.access_revocation_at, ue.hire_date::timestamptz), u.login
                          limit 500""")
                .param("t", tenant())
                .query((rs, n) -> new PlannedAccount(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), UserStatus.valueOf(rs.getString(5)), rs.getObject(6, UUID.class),
                        rs.getObject(7, UUID.class), rs.getObject(8, UUID.class), rs.getString(9), rs.getString(10),
                        rs.getObject(11, LocalDate.class), rs.getString(12),
                        instant(rs.getObject(13, OffsetDateTime.class)), rs.getObject(14, LocalDate.class),
                        instant(rs.getObject(15, OffsetDateTime.class))))
                .list();
    }

    // ------------------------------------------------------------------------------------------------ internals

    private record Link(UUID userAccountId, UUID employmentId, UUID personId, String status,
            Instant accessRevocationAt) {
    }

    /** Ends the employment's access; the user retires when nothing else of it is live. */
    private void revoke(UUID employmentId) {
        Link link = link(employmentId).orElseThrow();
        Instant now = clock.now();
        jdbc.sql("""
                        update core.user_employment set status = 'ENDED', ended_at = :now, version = version + 1
                         where tenant_id = :t and employment_id = :emp and status in ('PREVIEW','ACTIVE')""")
                .param("now", Timestamp.from(now)).param("t", tenant()).param("emp", employmentId).update();
        UserAccount u = load(link.userAccountId());
        List<Link> live = liveLinks(u.getId());
        if (!live.isEmpty()) {
            if (employmentId.equals(u.getEmploymentId())) {
                Link next = live.getFirst();
                u.linkEmployment(next.employmentId(), next.personId(), null, now);
                users.saveAndFlush(u);
            }
            log.info("Access of employment {} ended; user {} keeps {} other employment(s)", employmentId, u.getId(),
                    live.size());
            return;
        }
        if (u.getStatus() == UserStatus.FORMER_EMPLOYEE || u.getStatus() == UserStatus.DEACTIVATED) {
            return;
        }
        var handed = workflow.handOverTasksOf(u.getId(), HANDOVER_REASON);
        if (u.getStatus() == UserStatus.INVITED) {
            u.deactivate(null, now);   // never started: nothing to keep
        } else {
            u.retireToFormerEmployee(null, now);
        }
        users.saveAndFlush(u);
        publish(u);
        log.info("Access of user {} revoked ({}); {} open task(s) handed over", u.getId(), u.getStatus(),
                handed.size());
    }

    /** Live links other than ended / cancelled ones, excluding links whose own plan is already due. */
    private List<Link> liveLinks(UUID userId) {
        return jdbc.sql("""
                        select user_account_id, employment_id, person_id, status, access_revocation_at
                          from core.user_employment
                         where tenant_id = :t and user_account_id = :u and status in ('PREVIEW','ACTIVE')
                           and (access_revocation_at is null or access_revocation_at > :now)
                         order by (status = 'ACTIVE') desc, hire_date""")
                .param("t", tenant()).param("u", userId).param("now", Timestamp.from(clock.now()))
                .query((rs, n) -> new Link(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), instant(rs.getObject(5, OffsetDateTime.class))))
                .list();
    }

    private boolean hasLiveLink(UUID userId, UUID except) {
        return liveLinks(userId).stream().anyMatch(l -> !l.employmentId().equals(except));
    }

    private Optional<Link> link(UUID employmentId) {
        return jdbc.sql("""
                        select user_account_id, employment_id, person_id, status, access_revocation_at
                          from core.user_employment where tenant_id = :t and employment_id = :emp for update""")
                .param("t", tenant()).param("emp", employmentId)
                .query((rs, n) -> new Link(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), instant(rs.getObject(5, OffsetDateTime.class))))
                .optional();
    }

    private void upsertLink(UUID userId, Hire h, String status) {
        jdbc.sql("""
                        insert into core.user_employment (tenant_id, employment_id, user_account_id, person_id,
                               legal_entity_id, hire_type, hire_date, status, source_event_id)
                        values (:t, :emp, :u, :p, :le, :ht, :hd, :s, :e)
                        on conflict (tenant_id, employment_id) do update
                           set user_account_id = excluded.user_account_id, person_id = excluded.person_id,
                               legal_entity_id = excluded.legal_entity_id, hire_type = excluded.hire_type,
                               hire_date = excluded.hire_date, source_event_id = excluded.source_event_id,
                               status = case when core.user_employment.status = 'ACTIVE' then 'ACTIVE'
                                             else excluded.status end,
                               version = core.user_employment.version + 1""")
                .param("t", tenant()).param("emp", h.employmentId()).param("u", userId).param("p", h.personId())
                .param("le", h.legalEntityId()).param("ht", hireType(h.hireType())).param("hd", h.hireDate())
                .param("s", status).param("e", h.eventId()).update();
    }

    /** The person's user (rehire / concurrent hire), else the user of the previous employment. */
    private Optional<UserAccount> findUserOfPerson(UUID personId, UUID previousEmploymentId) {
        Optional<UUID> id = personId == null ? Optional.empty() : jdbc.sql("""
                        select id from core.user_account where tenant_id = :t and person_id = :p
                         order by (status = 'ACTIVE') desc, created_at limit 1""")
                .param("t", tenant()).param("p", personId).query(UUID.class).optional();
        if (id.isEmpty() && previousEmploymentId != null) {
            id = jdbc.sql("""
                            select id from core.user_account where tenant_id = :t and employment_id = :e
                            union
                            select user_account_id from core.user_employment where tenant_id = :t and employment_id = :e
                            limit 1""")
                    .param("t", tenant()).param("e", previousEmploymentId).query(UUID.class).optional();
        }
        return id.map(this::load);
    }

    /** A user created by hand with the same work e-mail and no employee link (e.g. the HR admin who is hired). */
    private Optional<UserAccount> unlinkedUserWithEmail(String email) {
        return jdbc.sql("""
                        select id from core.user_account where tenant_id = :t and person_id is null
                           and employment_id is null and (lower(email) = lower(:m) or lower(login) = lower(:m))
                         order by created_at limit 1""")
                .param("t", tenant()).param("m", email).query(UUID.class).optional().map(this::load);
    }

    private String chooseLogin(String workEmail, String employeeNo) {
        UUID tenant = tenant();
        if (workEmail != null && !users.existsLogin(tenant, workEmail)) {
            return workEmail.toLowerCase(Locale.ROOT);
        }
        if (employeeNo != null && !employeeNo.isBlank() && !users.existsLogin(tenant, employeeNo)) {
            return employeeNo;
        }
        throw ApiException.conflict("login-taken", "Neither the work e-mail nor the employee number is free as a login");
    }

    private Optional<String> workEmail(UUID personId) {
        WorkEmails source = workEmails.getIfAvailable();
        if (source == null || personId == null) {
            return Optional.empty();
        }
        return source.workEmail(tenant(), personId).filter(s -> !s.isBlank()).map(String::trim);
    }

    private static Instant revocationInstant(Termination t) {
        if (t.accessRevocationAt() != null) {
            return t.accessRevocationAt();
        }
        LocalDate d = t.accessRevocationDate() != null ? t.accessRevocationDate()
                : t.lastWorkingDate() != null ? t.lastWorkingDate() : t.terminationDate();
        return endOfDay(d);
    }

    /** 23:59 of {@code d} in Vietnam (US-PPL-061 default). */
    static Instant endOfDay(LocalDate d) {
        return d.atTime(LocalTime.of(23, 59)).atZone(BusinessClock.VIETNAM).toInstant();
    }

    private static String hireType(String t) {
        return t == null || !List.of("NEW", "REHIRE", "CONCURRENT").contains(t) ? "NEW" : t;
    }

    private void publish(UserAccount u) {
        events.publishEvent(new UserStatusChanged(u.getTenantId(), u.getId(), u.getStatus().name(),
                u.getIdentityId() == null ? null : u.getIdentityId().toString()));
    }

    private UserAccount load(UUID id) {
        return users.findByTenantIdAndId(tenant(), id).orElseThrow(() -> ApiException.notFound("User", id));
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static Instant instant(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }
}
