package vn.yourhrm.saas.internal.application.privacy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.api.ConsentChanged;
import vn.yourhrm.saas.internal.infra.SaasOutbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.privacy.ConsentStore;
import vn.yourhrm.saas.internal.infra.privacy.ConsentStore.ConsentRow;
import vn.yourhrm.saas.internal.infra.privacy.ConsentStore.NoticeRow;
import vn.yourhrm.saas.internal.infra.privacy.ConsentStore.PurposeRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.ConsentRegistry;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue.ConsentPurpose;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The single consent registry (BR-SAAS-080, US-SAAS-040/041, gap §5 #27): purposes (declared by the modules through
 * {@code PersonalDataCatalogue} plus the tenant's own {@code tenant.*} ones), versioned notices per purpose (vi/en,
 * effective date, DRAFT → PUBLISHED, immutable once published; a version may require a new consent), and consent
 * records with time, channel and the notice version the subject saw. Every change emits {@code saas.ConsentChanged}.
 * {@link #check} answers {@link ConsentChecks} ({@link SaasConsentChecks}) for the modules.
 */
@Service
public class ConsentService {

    /**
     * Where a consent was given or withdrawn (BR-SAAS-080, SAAS-P2C-03): ESS (an employee in self-service), DPO,
     * PAPER, CAREER_SITE (a candidate on the public career site), CANDIDATE_PORTAL (a candidate in the portal opened by
     * link). The channel must fit the subject ({@link #SUBJECT_CHANNELS}), so the record proves the context.
     */
    static final Set<String> CHANNELS = Set.of("ESS", "DPO", "PAPER", ConsentRegistry.CAREER_SITE,
            ConsentRegistry.CANDIDATE_PORTAL);

    /** Channels valid for each subject type: ESS only for a PERSON, the candidate channels only for a CANDIDATE. */
    static final Map<String, Set<String>> SUBJECT_CHANNELS = Map.of(
            ConsentChecks.PERSON, Set.of("ESS", "DPO", "PAPER"),
            ConsentChecks.CANDIDATE, Set.of("DPO", "PAPER", ConsentRegistry.CAREER_SITE,
                    ConsentRegistry.CANDIDATE_PORTAL));

    public record Purpose(String code, String module, String subjectType, String nameVi, String nameEn,
            boolean active, Integer currentNoticeVersion) {
    }

    public record DefinePurpose(String code, String subjectType, String nameVi, String nameEn, Boolean active) {
    }

    public record NoticeRequest(String titleVi, String titleEn, String bodyVi, String bodyEn, LocalDate validFrom,
            Boolean requiresReconsent, Integer version) {
    }

    /** One purpose as the subject sees it: the notice in effect and whether the subject's consent counts. */
    public record SubjectConsent(String purposeCode, String nameVi, String nameEn, NoticeRow notice, boolean consented,
            boolean reconsentRequired, ConsentRow current) {
    }

    private final ConsentStore store;
    private final PersonalDataInventoryService inventory;
    private final SaasOutbox outbox;
    private final BusinessClock clock;

    public ConsentService(ConsentStore store, PersonalDataInventoryService inventory, SaasOutbox outbox,
            BusinessClock clock) {
        this.store = store;
        this.inventory = inventory;
        this.outbox = outbox;
        this.clock = clock;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    // =============================================================================================== check API

    @SaasTransactional(readOnly = true)
    public boolean check(UUID tenantId, String subjectType, UUID subjectId, String purpose, Instant asOf) {
        Instant at = asOf == null ? clock.now() : asOf;
        Optional<ConsentRow> row = store.validAt(tenantId, subjectType, subjectId, purpose, at);
        if (row.isEmpty()) {
            return false;
        }
        int reconsent = store.reconsentVersion(tenantId, purpose, LocalDate.ofInstant(at, BusinessClock.VIETNAM));
        return version(row.get().noticeVersion()) >= reconsent;
    }

    private static int version(String noticeVersion) {
        try {
            return Integer.parseInt(noticeVersion);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ================================================================================================ purposes

    @SaasTransactional(readOnly = true)
    public List<Purpose> purposes() {
        LocalDate today = clock.today();
        List<Purpose> out = new ArrayList<>();
        for (ConsentPurpose p : inventory.modulePurposes()) {
            out.add(new Purpose(p.code(), p.module(), p.subjectType(), p.nameVi(), p.nameEn(), true,
                    store.currentNotice(tenant(), p.code(), today).map(NoticeRow::versionNo).orElse(null)));
        }
        for (PurposeRow p : store.purposes(tenant())) {
            out.add(new Purpose(p.purposeCode(), "tenant", p.subjectType(), p.nameVi(), p.nameEn(), p.active(),
                    store.currentNotice(tenant(), p.purposeCode(), today).map(NoticeRow::versionNo).orElse(null)));
        }
        return out;
    }

    Optional<Purpose> purpose(String code) {
        return purposes().stream().filter(p -> p.code().equals(code)).findFirst();
    }

    private Purpose requirePurpose(String code) {
        return purpose(code).orElseThrow(() -> ApiException.notFound("Consent purpose", code));
    }

    @SaasTransactional
    public Purpose definePurpose(DefinePurpose r) {
        if (r == null || r.code() == null || !r.code().matches("^tenant\\.[a-z0-9_]+$")) {
            throw ApiException.unprocessable("invalid-purpose-code",
                    "A tenant purpose code is tenant.<lower_snake_case>; module purposes are declared by the modules");
        }
        if (r.nameVi() == null || r.nameVi().isBlank()) {
            throw ApiException.unprocessable("name-required", "nameVi is required");
        }
        String st = r.subjectType() == null ? ConsentChecks.PERSON : r.subjectType();
        if (!Set.of(ConsentChecks.PERSON, ConsentChecks.CANDIDATE).contains(st)) {
            throw ApiException.unprocessable("invalid-subject-type", "subjectType is PERSON or CANDIDATE");
        }
        store.upsertPurpose(tenant(), r.code(), st, r.nameVi(), r.nameEn(), r.active() == null || r.active(), user());
        return requirePurpose(r.code());
    }

    // ================================================================================================= notices

    @SaasTransactional(readOnly = true)
    public List<NoticeRow> notices(String purposeCode) {
        return store.notices(tenant(), purposeCode);
    }

    @SaasTransactional
    public NoticeRow createNotice(String purposeCode, NoticeRequest r) {
        requirePurpose(purposeCode);
        validate(r);
        int v = store.nextNoticeVersion(tenant(), purposeCode);
        UUID id = store.insertNotice(tenant(), purposeCode, v, r.titleVi(), r.titleEn(), r.bodyVi(), r.bodyEn(),
                r.validFrom(), Boolean.TRUE.equals(r.requiresReconsent()), user());
        return store.notice(tenant(), id).orElseThrow();
    }

    @SaasTransactional
    public NoticeRow updateNotice(UUID id, NoticeRequest r) {
        NoticeRow n = store.notice(tenant(), id).orElseThrow(() -> ApiException.notFound("Consent notice", id));
        validate(r);
        if (!"DRAFT".equals(n.status())) {
            throw ApiException.conflict("notice-published", "A published notice is immutable; create a new version");
        }
        int ver = r.version() == null ? n.version() : r.version();
        if (store.updateDraft(tenant(), id, ver, r.titleVi(), r.titleEn(), r.bodyVi(), r.bodyEn(), r.validFrom(),
                Boolean.TRUE.equals(r.requiresReconsent())) == 0) {
            throw ApiException.conflict("stale-version", "The notice was changed by someone else");
        }
        return store.notice(tenant(), id).orElseThrow();
    }

    @SaasTransactional
    public NoticeRow publishNotice(UUID id, Integer version) {
        NoticeRow n = store.notice(tenant(), id).orElseThrow(() -> ApiException.notFound("Consent notice", id));
        if (!"DRAFT".equals(n.status())) {
            throw ApiException.conflict("notice-published", "The notice is already published");
        }
        if (store.publish(tenant(), id, version == null ? n.version() : version, user()) == 0) {
            throw ApiException.conflict("stale-version", "The notice was changed by someone else");
        }
        return store.notice(tenant(), id).orElseThrow();
    }

    private static void validate(NoticeRequest r) {
        if (r == null || r.titleVi() == null || r.titleVi().isBlank() || r.bodyVi() == null || r.bodyVi().isBlank()
                || r.validFrom() == null) {
            throw ApiException.unprocessable("notice-incomplete", "titleVi, bodyVi and validFrom are required");
        }
    }

    // ================================================================================================ consents

    /**
     * Records consent for the notice version the subject saw, which must be the version in effect today. Giving it
     * again for the same version changes nothing; a newer version replaces the earlier consent.
     */
    @SaasTransactional
    public ConsentRow give(String subjectType, UUID subjectId, String purposeCode, Integer noticeVersion,
            String channel) {
        Purpose p = requirePurpose(purposeCode);
        if (!p.active() || !p.subjectType().equals(subjectType)) {
            throw ApiException.unprocessable("purpose-not-applicable", "The purpose does not apply to this subject");
        }
        requireChannel(subjectType, channel);
        NoticeRow notice = store.currentNotice(tenant(), purposeCode, clock.today())
                .orElseThrow(() -> ApiException.unprocessable("no-published-notice",
                        "No notice is in effect for " + purposeCode + "; consent needs the text the subject saw"));
        if (noticeVersion == null || noticeVersion != notice.versionNo()) {
            throw ApiException.unprocessable("notice-version-mismatch", "Consent must reference notice version "
                    + notice.versionNo() + " in effect today", Map.of("currentVersion", notice.versionNo()));
        }
        UUID t = tenant();
        Instant now = clock.now();
        Optional<ConsentRow> current = store.givenForUpdate(t, subjectType, subjectId, purposeCode);
        if (current.isPresent() && current.get().noticeVersion().equals(String.valueOf(notice.versionNo()))) {
            return current.get();
        }
        current.ifPresent(c -> store.supersede(t, c.id(), now));
        UUID id = store.insertGiven(t, subjectType, subjectId, purposeCode, String.valueOf(notice.versionNo()),
                channel, now, null, user());
        outbox.publish(new ConsentChanged(t, id, subjectType, subjectId, purposeCode,
                String.valueOf(notice.versionNo()), "GIVEN", channel, now));
        return store.ofSubject(t, subjectType, subjectId).stream().filter(c -> c.id().equals(id)).findFirst()
                .orElseThrow();
    }

    /** Withdraws the current consent (any time, BR-SAAS-080); nothing to withdraw = 404. */
    @SaasTransactional
    public ConsentRow withdraw(String subjectType, UUID subjectId, String purposeCode, String channel) {
        requireChannel(subjectType, channel);
        UUID t = tenant();
        ConsentRow c = store.givenForUpdate(t, subjectType, subjectId, purposeCode)
                .orElseThrow(() -> ApiException.notFound("Consent", purposeCode));
        doWithdraw(t, c, channel);
        return store.ofSubject(t, subjectType, subjectId).stream().filter(x -> x.id().equals(c.id())).findFirst()
                .orElseThrow();
    }

    /** Every current consent of the subject (or of one purpose), for a WITHDRAW_CONSENT request; returns the purposes. */
    @SaasTransactional
    public List<String> withdrawAll(String subjectType, UUID subjectId, String purposeCode, String channel) {
        requireChannel(subjectType, channel);
        UUID t = tenant();
        List<String> done = new ArrayList<>();
        for (ConsentRow c : store.ofSubject(t, subjectType, subjectId)) {
            if ("GIVEN".equals(c.status()) && (purposeCode == null || purposeCode.equals(c.purposeCode()))) {
                doWithdraw(t, c, channel);
                done.add(c.purposeCode());
            }
        }
        return done;
    }

    private void doWithdraw(UUID t, ConsentRow c, String channel) {
        Instant now = clock.now();
        store.withdraw(t, c.id(), channel, now);
        outbox.publish(new ConsentChanged(t, c.id(), c.subjectType(), c.subjectId(), c.purposeCode(),
                c.noticeVersion(), "WITHDRAWN", channel, now));
    }

    static void requireChannel(String subjectType, String channel) {
        if (channel == null || !CHANNELS.contains(channel)) {
            throw ApiException.unprocessable("invalid-channel", "channel is one of " + CHANNELS);
        }
        Set<String> fits = SUBJECT_CHANNELS.getOrDefault(subjectType, Set.of());
        if (!fits.contains(channel)) {
            throw ApiException.unprocessable("channel-not-for-subject", "Channel " + channel + " is not valid for a "
                    + subjectType + "; valid: " + fits, Map.of("channel", channel, "subjectType",
                            String.valueOf(subjectType)));
        }
    }

    /** The subject's view: every applicable purpose with its notice in effect and the consent state. */
    @SaasTransactional(readOnly = true)
    public List<SubjectConsent> ofSubject(String subjectType, UUID subjectId) {
        UUID t = tenant();
        LocalDate today = clock.today();
        Instant now = clock.now();
        Map<String, ConsentRow> current = new LinkedHashMap<>();
        for (ConsentRow c : store.ofSubject(t, subjectType, subjectId)) {
            if ("GIVEN".equals(c.status())) {
                current.put(c.purposeCode(), c);
            }
        }
        List<SubjectConsent> out = new ArrayList<>();
        for (Purpose p : purposes()) {
            if (!p.active() || !p.subjectType().equals(subjectType)) {
                continue;
            }
            Optional<NoticeRow> notice = store.currentNotice(t, p.code(), today);
            ConsentRow c = current.get(p.code());
            boolean valid = check(t, subjectType, subjectId, p.code(), now);
            out.add(new SubjectConsent(p.code(), p.nameVi(), p.nameEn(), notice.orElse(null), valid,
                    c != null && !valid, c));
        }
        return out;
    }

    @SaasTransactional(readOnly = true)
    public List<ConsentRow> register(String purposeCode, String status, Integer limit) {
        return store.register(tenant(), purposeCode, status, limit == null ? 500 : Math.min(Math.max(limit, 1), 5000));
    }

    @SaasTransactional(readOnly = true)
    public List<ConsentRow> history(String subjectType, UUID subjectId) {
        return store.ofSubject(tenant(), subjectType, subjectId);
    }
}
