package vn.yourhrm.attendance.internal.application.capture;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Action;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Evaluation;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Outcome;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Policy;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Previous;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Signals;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.ZoneMode;
import vn.yourhrm.attendance.internal.domain.capture.IpRanges;
import vn.yourhrm.attendance.internal.domain.capture.PunchMerge;
import vn.yourhrm.attendance.internal.domain.capture.PunchMerge.Kept;
import vn.yourhrm.attendance.internal.domain.punch.PunchMatching;
import vn.yourhrm.attendance.internal.domain.punch.PunchParsing;
import vn.yourhrm.attendance.internal.domain.punch.PunchParsing.Normalised;
import vn.yourhrm.attendance.internal.infra.AttCipher;
import vn.yourhrm.attendance.internal.infra.AttCipher.Sealed;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.CaptureRow;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.NewCapture;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.OnlinePunch;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore.EmploymentDates;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore.Placement;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Mobile and ESS web check-in (BR-ATT-023 / 024, NFR-ATT-008 / 009 / 011): one T&amp;A transaction per check-in.
 *
 * <ol>
 * <li>Always the caller's own employment (SELF scope of {@code att.punch.checkin}); the channel must be switched on for
 * the legal entity, web check-in only for the allowed employee categories.</li>
 * <li>Idempotent by the client's reference: an offline app that sends a check-in again gets the first answer.</li>
 * <li>{@link CheckInRules} decides ACCEPTED / REVIEW / REJECTED from the policy (Core settings of the legal entity /
 * location), the zones and the signals; a REJECTED check-in stores no punch, a REVIEW one stores a REVIEW punch that
 * daily processing ignores until a reviewer accepts it, an ACCEPTED one a VALID punch (or MERGED within the merge
 * window, BR-ATT-026).</li>
 * <li>GPS position, IP and selfie are sealed under the person's subject key and kept only with the person's consent
 * ({@code att.checkin_location} / {@code att.checkin_selfie}) and only until {@code purge_after}; they are evaluated
 * in memory either way, never logged, never put in an event or the row audit.</li>
 * </ol>
 */
@Service
public class CheckInService {

    static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    static final int MAX_SELFIE_BYTES = 2 * 1024 * 1024;
    static final Set<String> SELFIE_TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    /** Window of the impossible-travel check (NFR-ATT-009). */
    static final Duration TRAVEL_WINDOW = Duration.ofHours(12);
    static final String GEO_COLUMN = "att.punch_capture.geo";
    static final String IP_COLUMN = "att.punch_capture.ip";
    static final String SELFIE_COLUMN = "att.punch_selfie.photo";

    public record Selfie(String contentType, String data, BigDecimal livenessScore, Boolean livenessPassed) {
    }

    public record CheckInRequest(UUID employmentId, String clientRef, String direction, Double latitude,
            Double longitude, Double accuracyM, String ssid, String bssid, Boolean mockLocation, Boolean rooted,
            Instant clientCapturedAt, Selfie selfie) {
    }

    public record CheckInResult(UUID captureId, boolean replay, String channel, String outcome, List<String> reasons,
            String direction, Instant punchAt, LocalDate workDate, boolean locationKept, boolean selfieKept) {
    }

    /** What the check-in screen needs to know before the employee presses the button. */
    public record CheckInOptions(UUID employmentId, boolean mobileEnabled, boolean webEnabled, boolean webAllowed,
            String zoneMode, boolean selfieRequired, boolean livenessRequired, boolean locationConsent,
            boolean selfieConsent, List<CheckInView> today) {
    }

    /** A check-in as the employee / reviewer sees it: no coordinates, no IP, no photo. */
    public record CheckInView(UUID id, UUID employmentId, String channel, Instant capturedAt,
            Instant clientCapturedAt, UUID legalEntityId, UUID locationId, String direction, String outcome,
            List<String> reasons, UUID geofenceId, Integer distanceM, Integer accuracyM, Boolean wifiMatched,
            Boolean ipAllowed, boolean mockLocation, List<String> integrityFlags, boolean hasSelfie,
            String reviewStatus, Instant reviewedAt, String reviewNote, boolean sensitivePurged) {

        static CheckInView of(CaptureRow c) {
            return new CheckInView(c.id(), c.employmentId(), c.channel(), c.capturedAt(), c.clientCapturedAt(),
                    c.legalEntityId(), c.locationId(), c.direction(), c.outcome(), c.reasons(), c.geofenceId(),
                    c.distanceM(), c.accuracyM(), c.wifiMatched(), c.ipAllowed(), c.mockLocation(),
                    c.integrityFlags(), c.selfieId() != null, c.reviewStatus(), c.reviewedAt(), c.reviewNote(),
                    c.purgedAt() != null);
        }
    }

    /** The sensitive values of one check-in, for a holder of {@code att.punch_capture.view_sensitive} (audited). */
    public record SensitiveView(UUID captureId, Double latitude, Double longitude, Double accuracyM, String ip,
            boolean purged) {
    }

    public record SelfieContent(String contentType, byte[] data) {
    }

    private final CaptureStore store;
    private final PunchStore punches;
    private final Settings settings;
    private final AuthorizationService authz;
    private final AttCipher cipher;
    private final ObjectProvider<ConsentChecks> consents;
    private final CaptureRecomputeQueue recompute;
    private final AuditLog audit;
    private final BusinessClock clock;

    public CheckInService(CaptureStore store, PunchStore punches, Settings settings, AuthorizationService authz,
            AttCipher cipher, ObjectProvider<ConsentChecks> consents, CaptureRecomputeQueue recompute, AuditLog audit,
            BusinessClock clock) {
        this.store = store;
        this.punches = punches;
        this.settings = settings;
        this.authz = authz;
        this.cipher = cipher;
        this.consents = consents;
        this.recompute = recompute;
        this.audit = audit;
        this.clock = clock;
    }

    // ============================================================================================ employee

    /** The caller's employment for a check-in: the requested one when it is theirs, else their only active one. */
    private EmploymentDates own(UUID requested, LocalDate today) {
        Set<UUID> ids = authz.scopeFor(AttendancePermissions.PUNCH_CHECKIN, today).employmentIds();
        if (ids.isEmpty()) {
            throw ApiException.notFound("Employee record of the current user", "me");
        }
        if (requested != null) {
            if (!ids.contains(requested)) {
                throw ApiException.notFound("Employment", requested);
            }
            return punches.employment(requested).orElseThrow(() -> ApiException.notFound("Employment", requested));
        }
        List<EmploymentDates> active = ids.stream().map(punches::employment).flatMap(Optional::stream)
                .filter(e -> e.employedOn(today)).toList();
        if (active.size() != 1) {
            throw ApiException.unprocessable(active.isEmpty() ? "not-employed" : "employment-required",
                    active.isEmpty() ? "You have no employment in force today"
                            : "You have several employments: choose the one you check in for");
        }
        return active.getFirst();
    }

    @AttTransactional(readOnly = true)
    public CheckInOptions options(UUID employmentId) {
        LocalDate today = clock.today();
        EmploymentDates e = own(employmentId, today);
        Placement pl = punches.placement(e.employmentId(), today).orElse(new Placement(e.legalEntityId(), null, null));
        Settings.Scope le = new Settings.Scope(pl.legalEntityId(), null);
        Settings.Scope loc = new Settings.Scope(pl.legalEntityId(), pl.locationId());
        UUID person = punches.personOf(e.employmentId()).orElse(null);
        Instant start = today.atStartOfDay(ZONE).toInstant();
        return new CheckInOptions(e.employmentId(), settings.booleanValue(CaptureCatalogues.MOBILE_ENABLED, le, today),
                settings.booleanValue(CaptureCatalogues.WEB_ENABLED, le, today), webGroupAllowed(e, pl, today),
                settings.stringValue(CaptureCatalogues.ZONE_MODE, loc, today),
                settings.booleanValue(CaptureCatalogues.SELFIE_REQUIRED, loc, today),
                settings.booleanValue(CaptureCatalogues.LIVENESS_REQUIRED, loc, today),
                consent(person, CaptureCatalogues.CONSENT_LOCATION), consent(person, CaptureCatalogues.CONSENT_SELFIE),
                store.capturesOfEmployment(e.employmentId(), start, start.plus(Duration.ofDays(1)), 50).stream()
                        .map(CheckInView::of).toList());
    }

    @AttTransactional(readOnly = true)
    public List<CheckInView> myCheckIns(UUID employmentId, LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from) || from.plusDays(62).isBefore(to)) {
            throw ApiException.unprocessable("invalid-range", "from <= to, at most 62 days");
        }
        EmploymentDates e = own(employmentId, clock.today());
        return store.capturesOfEmployment(e.employmentId(), from.atStartOfDay(ZONE).toInstant(),
                to.plusDays(1).atStartOfDay(ZONE).toInstant(), 500).stream().map(CheckInView::of).toList();
    }

    /** A check-in of the caller on {@code channel} (MOBILE or WEB) from {@code ip}. */
    @AttTransactional
    public CheckInResult checkIn(String channel, CheckInRequest r, String ip) {
        String ref = r.clientRef() == null ? "" : r.clientRef().strip();
        if (ref.isEmpty() || ref.length() > 80) {
            throw ApiException.unprocessable("invalid-client-ref", "clientRef is 1-80 characters");
        }
        String direction = r.direction() == null ? "UNKNOWN" : PunchParsing.direction(r.direction());
        if (direction == null) {
            throw ApiException.unprocessable("invalid-direction", "direction is IN, OUT or UNKNOWN");
        }
        LocalDate today = clock.today();
        EmploymentDates e = own(r.employmentId(), today);
        Optional<CaptureRow> seen = store.captureByClientRef(e.employmentId(), ref);
        if (seen.isPresent()) {
            return result(seen.get(), true);
        }
        if (!e.employedOn(today)) {
            throw ApiException.unprocessable("not-employed", "The employment is not in force today");
        }
        Placement pl = punches.placement(e.employmentId(), today).orElse(new Placement(e.legalEntityId(), null, null));
        Settings.Scope le = new Settings.Scope(pl.legalEntityId(), null);
        Settings.Scope loc = new Settings.Scope(pl.legalEntityId(), pl.locationId());
        boolean mobile = CheckInRules.MOBILE.equals(channel);
        if (!settings.booleanValue(mobile ? CaptureCatalogues.MOBILE_ENABLED : CaptureCatalogues.WEB_ENABLED, le,
                today)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "checkin-channel-disabled",
                    (mobile ? "Mobile" : "Web") + " check-in is not enabled for your legal entity");
        }
        if (!mobile && !webGroupAllowed(e, pl, today)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "web-checkin-not-allowed",
                    "Web check-in is not enabled for your employee group");
        }
        byte[] photo = mobile ? photo(r.selfie()) : null;
        Policy policy = policy(le, loc, today);
        UUID person = punches.personOf(e.employmentId())
                .orElseThrow(() -> ApiException.notFound("Employee record of the current user", "me"));
        UUID tenant = TenantContext.current().tenantId();
        Instant now = Instant.now();

        Previous previous = null;
        if (mobile) {
            previous = store.latestSealedPosition(e.employmentId(), now.minus(TRAVEL_WINDOW))
                    .map(p -> previous(tenant, p)).orElse(null);
        }
        Signals s = new Signals(channel, mobile ? r.latitude() : null, mobile ? r.longitude() : null,
                mobile ? r.accuracyM() : null, mobile ? r.ssid() : null, mobile ? r.bssid() : null,
                mobile ? r.mockLocation() : null, mobile ? r.rooted() : null, photo != null,
                r.selfie() == null ? null : r.selfie().livenessPassed(), ip, now,
                mobile ? r.clientCapturedAt() : null);
        // D-ta-dev2-04: the selfie consent is part of the decision (no consent + selfie required → REVIEW)
        boolean selfieConsent = consent(person, CaptureCatalogues.CONSENT_SELFIE);
        Evaluation ev = CheckInRules.evaluate(policy,
                s, mobile ? store.zonesFor(pl.legalEntityId(), pl.locationId(), today) : List.of(), previous,
                selfieConsent);

        // --- sensitive values: kept only with consent, sealed, purged after the retention
        long retention = Math.max(1, settings.longValue(CaptureCatalogues.RETENTION_DAYS, le, today));
        LocalDate purgeAfter = today.plusDays(retention);
        boolean keepLocation = consent(person, CaptureCatalogues.CONSENT_LOCATION);
        boolean keepSelfie = photo != null && selfieConsent;
        List<String> flags = new ArrayList<>(ev.integrityFlags());
        Sealed geo = null;
        Sealed ipSealed = null;
        if (keepLocation) {
            if (mobile && r.latitude() != null && r.longitude() != null) {
                geo = cipher.encrypt(tenant, person, GEO_COLUMN, geo(r));
            }
            ipSealed = cipher.encrypt(tenant, person, IP_COLUMN, ip);
        } else if (mobile && r.latitude() != null) {
            flags.add("LOCATION_NOT_KEPT");
        }
        if (photo != null && !keepSelfie) {
            flags.add("SELFIE_NOT_KEPT");
        }

        UUID captureId = Ids.newId();
        UUID selfieId = keepSelfie ? Ids.newId() : null;
        Instant punchAt = ev.outcome() != Outcome.REJECTED && r.clientCapturedAt() != null && mobile
                && !r.clientCapturedAt().isAfter(now) ? r.clientCapturedAt() : now;
        UUID rawPunch = null;
        LocalDate hint = null;
        if (ev.outcome() != Outcome.REJECTED) {
            Normalised local = PunchParsing.normalise(channel, "EMP:" + e.employmentId(),
                    LocalDateTime.ofInstant(punchAt, ZONE), ZONE);
            // idempotency is the client reference: each check-in is its own punch (a double tap in the same second
            // is merged below, not refused as a duplicate)
            Normalised n = new Normalised(local.punchAt(), local.localTs(), local.tzName(), local.workDateHint(),
                    PunchParsing.dedupKey(channel, "EMP:" + e.employmentId() + "|" + captureId, local.punchAt()));
            String status = ev.outcome() == Outcome.ACCEPTED ? PunchMatching.VALID : "REVIEW";
            UUID mergedInto = null;
            if (PunchMatching.VALID.equals(status)) {
                long window = Math.max(0, settings.longValue(CaptureCatalogues.MERGE_WINDOW_SECONDS, le, today));
                List<Kept> kept = store.validPunches(e.employmentId(), n.workDateHint().minusDays(1),
                        n.workDateHint().plusDays(1)).stream().map(x -> new Kept((UUID) x[0], (Instant) x[1]))
                        .toList();
                Optional<Kept> into = PunchMerge.into(kept, n.punchAt(), Duration.ofSeconds(window));
                if (into.isPresent()) {
                    mergedInto = into.get().id();
                    status = "MERGED";
                }
            }
            rawPunch = store.insertPunch(new OnlinePunch(n, n.punchAt(), null, channel, null, channel,
                    "EMP:" + e.employmentId(), direction, null, null, captureId, e.employmentId(), pl, null, status,
                    mergedInto)).orElseThrow(() -> ApiException.conflict("punch-already-recorded",
                            "A punch at this second is already recorded"));
            hint = n.workDateHint();
            if (PunchMatching.VALID.equals(status)) {
                afterCommit(tenant, e.employmentId(), hint);
            }
        }
        int keyVersion = geo != null ? geo.keyVersion() : ipSealed != null ? ipSealed.keyVersion() : 0;
        if (!store.insertCapture(new NewCapture(captureId, e.employmentId(), person, channel, ref, now,
                mobile ? r.clientCapturedAt() : null, pl.legalEntityId(), pl.locationId(), direction,
                ev.outcome().name(), ev.reasons(), ev.zoneId(), keepLocation ? ev.distanceM() : null,
                mobile && r.accuracyM() != null ? (int) Math.round(Math.min(r.accuracyM(), 1e6)) : null,
                ev.wifiMatched(), ev.ipAllowed(), ev.mockLocation(), flags, geo == null ? null : geo.ciphertext(),
                ipSealed == null ? null : ipSealed.ciphertext(), geo != null || ipSealed != null ? keyVersion : null,
                selfieId, rawPunch, hint, ev.outcome() == Outcome.REVIEW ? "PENDING" : null, purgeAfter))) {
            // a concurrent replay of the same reference won: roll back and let the client retry for its answer
            throw ApiException.conflict("checkin-in-progress", "The same check-in is being stored; retry");
        }
        if (keepSelfie) {
            Sealed sealed = cipher.encryptBytes(tenant, person, SELFIE_COLUMN, photo);
            store.insertSelfie(selfieId, captureId, person, r.selfie().contentType().strip().toLowerCase(Locale.ROOT),
                    photo.length, sealed.ciphertext(), sealed.keyVersion(), r.selfie().livenessScore(),
                    r.selfie().livenessPassed(), purgeAfter);
        }
        return new CheckInResult(captureId, false, channel, ev.outcome().name(), ev.reasons(), direction,
                rawPunch == null ? null : punchAt, hint, geo != null, keepSelfie);
    }

    private CheckInResult result(CaptureRow c, boolean replay) {
        Instant at = c.rawPunchId() == null ? null
                : c.clientCapturedAt() != null && "MOBILE".equals(c.channel()) ? c.clientCapturedAt() : c.capturedAt();
        return new CheckInResult(c.id(), replay, c.channel(), c.outcome(), c.reasons(), c.direction(), at,
                c.punchHint(), false, c.selfieId() != null);
    }

    private void afterCommit(UUID tenant, UUID employment, LocalDate day) {
        Map<UUID, LocalDate[]> range = Map.of(employment, new LocalDate[] {day, day});
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    recompute.add(tenant, range);
                }
            });
        } else {
            recompute.add(tenant, range);
        }
    }

    private boolean webGroupAllowed(EmploymentDates e, Placement pl, LocalDate today) {
        Object v = settings.value(CaptureCatalogues.WEB_GROUPS, new Settings.Scope(pl.legalEntityId(), null), today);
        List<String> groups = strings(v);
        if (groups.isEmpty()) {
            return true;
        }
        return store.employeeCategory(e.employmentId(), today).map(groups::contains).orElse(false);
    }

    private Policy policy(Settings.Scope le, Settings.Scope loc, LocalDate today) {
        List<String> ranges = strings(settings.value(CaptureCatalogues.WEB_IP_RANGES, loc, today)).stream()
                .filter(IpRanges::valid).toList();
        return new Policy(ZoneMode.valueOf(settings.stringValue(CaptureCatalogues.ZONE_MODE, loc, today)),
                Action.valueOf(settings.stringValue(CaptureCatalogues.OUTSIDE_ACTION, loc, today)),
                Action.valueOf(settings.stringValue(CaptureCatalogues.SPOOF_ACTION, le, today)),
                settings.booleanValue(CaptureCatalogues.SELFIE_REQUIRED, loc, today),
                settings.booleanValue(CaptureCatalogues.LIVENESS_REQUIRED, loc, today),
                (int) settings.longValue(CaptureCatalogues.MAX_ACCURACY_M, loc, today), ranges,
                (int) Math.max(1, settings.longValue(CaptureCatalogues.OFFLINE_MAX_HOURS, le, today)));
    }

    static List<String> strings(Object v) {
        if (v instanceof List<?> l) {
            return l.stream().filter(java.util.Objects::nonNull).map(Object::toString).map(String::strip)
                    .filter(x -> !x.isEmpty()).toList();
        }
        return List.of();
    }

    private boolean consent(UUID person, String purpose) {
        ConsentChecks c = consents.getIfAvailable();
        return person != null && c != null
                && c.hasConsent(TenantContext.current().tenantId(), ConsentChecks.PERSON, person, purpose,
                        Instant.now());
    }

    private static byte[] photo(Selfie s) {
        if (s == null || s.data() == null || s.data().isBlank()) {
            return null;
        }
        String type = s.contentType() == null ? "" : s.contentType().strip().toLowerCase(Locale.ROOT);
        if (!SELFIE_TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-selfie-type", "The selfie is a JPEG, PNG or WebP image");
        }
        if (s.data().length() > MAX_SELFIE_BYTES / 3 * 4 + 8) {
            throw ApiException.unprocessable("selfie-too-large", "The selfie is at most 2 MB");
        }
        byte[] b;
        try {
            b = Base64.getDecoder().decode(s.data().strip());
        } catch (IllegalArgumentException ex) {
            throw ApiException.unprocessable("invalid-selfie", "The selfie is not valid base64");
        }
        if (b.length == 0 || b.length > MAX_SELFIE_BYTES) {
            throw ApiException.unprocessable("selfie-too-large", "The selfie is at most 2 MB");
        }
        return b;
    }

    private static String geo(CheckInRequest r) {
        return r.latitude() + ";" + r.longitude() + ";" + (r.accuracyM() == null ? "" : r.accuracyM());
    }

    private Previous previous(UUID tenant, Object[] row) {
        String plain = cipher.decrypt(tenant, (UUID) row[3], GEO_COLUMN, (byte[]) row[1], (Integer) row[2]);
        double[] g = parseGeo(plain);
        return g == null ? null : new Previous((Instant) row[0], g[0], g[1]);
    }

    static double[] parseGeo(String plain) {
        if (plain == null) {
            return null;
        }
        String[] p = plain.split(";", -1);
        try {
            double[] out = new double[] {Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.NaN};
            if (p.length > 2 && !p[2].isEmpty()) {
                out[2] = Double.parseDouble(p[2]);
            }
            return out;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ============================================================================================ reviewer

    private CaptureRow visible(UUID id, String permission) {
        CaptureRow c = store.capture(id).orElseThrow(() -> ApiException.notFound("Check-in", id));
        ScopePredicate scope = authz.scopeFor(permission, clock.today());
        if (!scope.covers(c.legalEntityId(), null, c.locationId(), c.employmentId())) {
            throw ApiException.notFound("Check-in", id);
        }
        return c;
    }

    @AttTransactional(readOnly = true)
    public List<CheckInView> list(LocalDate from, LocalDate to, String reviewStatus, String outcome, int limit,
            int offset) {
        if (from == null || to == null || to.isBefore(from) || from.plusDays(93).isBefore(to)) {
            throw ApiException.unprocessable("invalid-range", "from <= to, at most 93 days");
        }
        return store.captures(from.atStartOfDay(ZONE).toInstant(), to.plusDays(1).atStartOfDay(ZONE).toInstant(),
                blankToNull(reviewStatus), blankToNull(outcome),
                authz.scopeFor(AttendancePermissions.PUNCH_REVIEW, clock.today()), Math.clamp(limit, 1, 500),
                Math.max(0, offset)).stream().map(CheckInView::of).toList();
    }

    @AttTransactional(readOnly = true)
    public CheckInView get(UUID id) {
        return CheckInView.of(visible(id, AttendancePermissions.PUNCH_REVIEW));
    }

    /** Accepts (the punch becomes VALID) or rejects (IGNORED) a check-in held for review. */
    @AttTransactional
    public CheckInView decide(UUID id, boolean approve, String note) {
        CaptureRow c = visible(id, AttendancePermissions.PUNCH_REVIEW);
        if (!"PENDING".equals(c.reviewStatus())) {
            throw ApiException.conflict("checkin-not-pending", "The check-in is not awaiting review");
        }
        if (!approve && (note == null || note.isBlank())) {
            throw ApiException.unprocessable("reason-required", "A rejection needs a note");
        }
        UUID me = TenantContext.current().userAccountId();
        if (me != null && c.employmentId() != null
                && authz.scopeFor(AttendancePermissions.PUNCH_CHECKIN, clock.today()).employmentIds()
                        .contains(c.employmentId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "own-checkin", "You cannot review your own check-in");
        }
        String n = note == null ? null : note.strip();
        if (!store.decide(id, approve ? "APPROVED" : "REJECTED", n)) {
            throw ApiException.conflict("checkin-not-pending", "The check-in is not awaiting review");
        }
        if (c.rawPunchId() != null && !store.resolveReview(c.rawPunchId(), c.punchHint(),
                approve ? PunchMatching.VALID : "IGNORED")) {
            throw ApiException.conflict("punch-already-resolved", "The punch of this check-in is already resolved");
        }
        audit.record(new BusinessAction(approve ? "APPROVE" : "REJECT", "att", "punch_capture", id,
                c.legalEntityId(), Map.of("reasons", String.join(",", c.reasons()))));
        if (approve && c.punchHint() != null) {
            afterCommit(TenantContext.current().tenantId(), c.employmentId(), c.punchHint());
        }
        return CheckInView.of(store.capture(id).orElseThrow());
    }

    /** GPS position and IP of a check-in (NFR-ATT-008): audited read, null once purged or never kept. */
    @AttTransactional
    public SensitiveView sensitive(UUID id) {
        CaptureRow c = visible(id, AttendancePermissions.CAPTURE_SENSITIVE_VIEW);
        Object[] s = store.sealed(id).orElseThrow();
        UUID tenant = TenantContext.current().tenantId();
        audit.record(new BusinessAction("VIEW", "att", "punch_capture_sensitive", id, c.legalEntityId(),
                Map.of("fields", "location,ip")));
        if (s[2] == null) {
            return new SensitiveView(id, null, null, null, null, c.purgedAt() != null);
        }
        double[] g = parseGeo(cipher.decrypt(tenant, (UUID) s[3], GEO_COLUMN, (byte[]) s[0], (Integer) s[2]));
        String ip = cipher.decrypt(tenant, (UUID) s[3], IP_COLUMN, (byte[]) s[1], (Integer) s[2]);
        return new SensitiveView(id, g == null ? null : g[0], g == null ? null : g[1],
                g == null || Double.isNaN(g[2]) ? null : g[2], ip, c.purgedAt() != null);
    }

    /** The selfie of a check-in (audited); 404 when none was kept or it was purged. */
    @AttTransactional
    public SelfieContent selfie(UUID id) {
        CaptureRow c = visible(id, AttendancePermissions.CAPTURE_SENSITIVE_VIEW);
        if (c.selfieId() == null) {
            throw ApiException.notFound("Selfie of check-in", id);
        }
        Object[] s = store.selfie(c.selfieId()).orElseThrow(() -> ApiException.notFound("Selfie of check-in", id));
        if (s[1] == null) {
            throw new ApiException(HttpStatus.GONE, "selfie-purged", "The selfie was deleted after its retention");
        }
        audit.record(new BusinessAction("VIEW", "att", "punch_selfie", c.selfieId(), c.legalEntityId(), Map.of()));
        byte[] data = cipher.decryptBytes(TenantContext.current().tenantId(), (UUID) s[3], SELFIE_COLUMN,
                (byte[]) s[1], (Integer) s[2]);
        return new SelfieContent((String) s[0], data);
    }

    // =========================================================================================== retention

    /** Purges the sealed position / IP and the selfies past their retention date (current tenant); the counts. */
    @AttTransactional
    public int[] purgeExpired(LocalDate today) {
        int captures = 0;
        int selfies = 0;
        int n;
        do {
            n = store.purgeCaptures(today, 1000);
            captures += n;
        } while (n == 1000);
        do {
            n = store.purgeSelfies(today, 1000);
            selfies += n;
        } while (n == 1000);
        return new int[] {captures, selfies};
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }
}
