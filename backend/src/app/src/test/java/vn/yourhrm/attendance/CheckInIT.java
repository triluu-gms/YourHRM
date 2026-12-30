package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.capture.CaptureCatalogues;
import vn.yourhrm.attendance.internal.application.capture.CaptureRecomputeQueue;
import vn.yourhrm.attendance.internal.application.capture.CheckInService;
import vn.yourhrm.attendance.internal.application.schedule.AssignmentProjection;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Mobile and ESS web check-in (Dev2 ta-p2: BR-ATT-023 / 024, NFR-ATT-008 / 009 / 011): geofence + Wi-Fi decisions,
 * review of held check-ins, spoofed locations, consent-bound sealed GPS / IP / selfie with audited reads and the
 * retention purge, web check-in by employee group and IP range, idempotent replays, response time.
 */
class CheckInIT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final LocalDate HIRE = LocalDate.of(2020, 1, 1);
    /** Office centre (Hồ Gươm, Hà Nội). */
    static final double LAT = 21.028511;
    static final double LNG = 105.852020;

    @Autowired
    AssignmentProjection projection;

    @Autowired
    CaptureRecomputeQueue recompute;

    @Autowired
    CheckInService checkIns;

    @Autowired
    List<DataSubjectRequestHandler> dsrHandlers;

    record World(UUID tenant, TestUser admin, TestUser ess, TestUser reviewer, UUID le, Employee emp) {
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        List<String> perms = new ArrayList<>(FIX.allCorePermissions());
        perms.addAll(List.of(AttendancePermissions.GEOFENCE_VIEW, AttendancePermissions.GEOFENCE_UPDATE,
                AttendancePermissions.PUNCH_VIEW));
        UUID role = FIX.role(tenant, "TA_ADMIN", false, perms.toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "ta-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID le = FIX.legalEntity(tenant, "LE1");
        var unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        Employee emp = PPL.employee(tenant, le, unit, "Lê", "Minh", HIRE);
        TestUser ess = PPL.userWith(tenant, "SELF", List.of(), AttendancePermissions.PUNCH_CHECKIN);
        PPL.link(ess, emp);
        TestUser reviewer = PPL.userWith(tenant, "LEGAL_ENTITY", List.of(le), AttendancePermissions.PUNCH_REVIEW,
                AttendancePermissions.CAPTURE_SENSITIVE_VIEW);
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, ?, 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                tenant, emp.employmentId(), emp.personId(), le, HIRE, Ids.newId());
        TenantContext ctx = new TenantContext(tenant, admin.userId(), admin.identityId().toString(), "it", "vi");
        TenantContext.runWith(ctx, () -> projection.apply(new LineVersion(Ids.newId(), emp.assignmentKey(),
                emp.employmentId(), emp.personId(), "PRIMARY", le, unit.id(), null, null, null, null, null, "STAFF",
                "FULL_TIME", BigDecimal.ONE, HIRE, null), false));
        return new World(tenant, admin, ess, reviewer, le, emp);
    }

    void setting(World w, String key, String value) throws Exception {
        mvc.perform(put("/api/v1/core/settings/" + key).with(as(w.admin())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"level\":\"LEGAL_ENTITY\",\"legalEntityId\":\"%s\",\"value\":%s,\"validFrom\":\"2020-01-01\"}"
                        .formatted(w.le(), value)))
                .andExpect(status().isOk());
    }

    void consent(World w, String purpose) {
        ADMIN.update("""
                insert into saas.consent_record (tenant_id, subject_type, subject_id, purpose_code, notice_version,
                       status, channel, given_at)
                values (?, 'PERSON', ?, ?, '1', 'GIVEN', 'WEB', now() - interval '1 hour')""",
                w.tenant(), w.emp().personId(), purpose);
    }

    UUID zone(World w) throws Exception {
        return UUID.fromString(JsonPath.read(body(json(w.admin(), post(BASE + "/geofences"), """
                {"code":"hq","name":"Trụ sở","legalEntityId":"%s","latitude":%s,"longitude":%s,"radiusM":150,
                 "wifi":[{"ssid":"OFFICE","bssid":"AA-BB-CC-00-11-22"}]}""".formatted(w.le(), LAT, LNG))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("HQ"))
                .andExpect(jsonPath("$.wifi[0].bssid").value("aa:bb:cc:00:11:22"))), "$.id"));
    }

    ResultActions json(TestUser u, MockHttpServletRequestBuilder req, String body) throws Exception {
        return mvc.perform(req.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    ResultActions mobile(World w, String ref, String extra) throws Exception {
        return json(w.ess(), post(BASE + "/me/check-ins/mobile"),
                "{\"clientRef\":\"%s\",\"direction\":\"IN\"%s}".formatted(ref, extra));
    }

    static String at(double lat, double lng) {
        return ",\"latitude\":%s,\"longitude\":%s,\"accuracyM\":12".formatted(lat, lng);
    }

    // ============================================================================================ tests

    @Test
    void aMobileCheckInInsideTheZoneIsAcceptedWithSealedLocationAndSelfieAndReplaysIdempotently() throws Exception {
        World w = world("att-ci-mobile");
        setting(w, CaptureCatalogues.MOBILE_ENABLED, "true");
        setting(w, CaptureCatalogues.SELFIE_REQUIRED, "true");
        zone(w);
        consent(w, CaptureCatalogues.CONSENT_LOCATION);
        consent(w, CaptureCatalogues.CONSENT_SELFIE);
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3, 4, 5};
        String selfie = ",\"selfie\":{\"contentType\":\"image/jpeg\",\"data\":\"%s\",\"livenessPassed\":true}"
                .formatted(Base64.getEncoder().encodeToString(jpeg));

        mvc.perform(get(BASE + "/me/check-in").with(as(w.ess()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.mobileEnabled").value(true)).andExpect(jsonPath("$.locationConsent").value(true));
        // no selfie although required: refused, nothing stored as a punch
        mobile(w, "r0", at(LAT + 0.0003, LNG)).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REJECTED"))
                .andExpect(jsonPath("$.reasons[0]").value("SELFIE_MISSING"));
        String r = body(mobile(w, "r1", at(LAT + 0.0003, LNG) + selfie).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ACCEPTED")).andExpect(jsonPath("$.locationKept").value(true))
                .andExpect(jsonPath("$.selfieKept").value(true)));
        String id = JsonPath.read(r, "$.captureId");
        // the app re-sends it (no network answer): same capture, no second punch
        mobile(w, "r1", at(LAT + 0.0003, LNG) + selfie).andExpect(status().isOk())
                .andExpect(jsonPath("$.replay").value(true)).andExpect(jsonPath("$.captureId").value(id));

        List<Map<String, Object>> punches = ADMIN.queryForList("""
                select source, validation_status, geo_enc, photo_ref_enc, capture_id from att.raw_punch
                 where tenant_id = ?""", w.tenant());
        assertThat(punches).hasSize(1);
        assertThat(punches.getFirst()).containsEntry("source", "MOBILE").containsEntry("validation_status", "VALID")
                .containsEntry("geo_enc", null).containsEntry("photo_ref_enc", null);
        Map<String, Object> cap = ADMIN.queryForMap("""
                select geo_enc, ip_enc, distance_m, purge_after from att.punch_capture where tenant_id = ? and id = ?::uuid""",
                w.tenant(), id);
        assertThat((byte[]) cap.get("geo_enc")).isNotEmpty();
        assertThat(new String((byte[]) cap.get("geo_enc"), StandardCharsets.ISO_8859_1)).doesNotContain("21.02");
        assertThat((Integer) cap.get("distance_m")).isBetween(20, 50);
        assertThat(cap.get("purge_after").toString()).isEqualTo(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"))
                .plusDays(90).toString());
        // no event carries coordinates
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.outbox_event where tenant_id = ? and payload::text like '%21.02%'""",
                Integer.class, w.tenant())).isZero();
        assertThat(recompute.size()).isPositive();

        // the employee cannot read the sensitive values; the reviewer can, audited
        mvc.perform(get(BASE + "/check-ins/" + id + "/sensitive").with(as(w.ess()))).andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/check-ins/" + id + "/sensitive").with(as(w.reviewer()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.latitude").value(LAT + 0.0003)).andExpect(jsonPath("$.ip").value("127.0.0.1"));
        mvc.perform(get(BASE + "/check-ins/" + id + "/selfie").with(as(w.reviewer()))).andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg")).andExpect(content().bytes(jpeg));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'VIEW'
                   and object_type in ('punch_capture_sensitive', 'punch_selfie')""", Integer.class, w.tenant()))
                .isEqualTo(2);

        // retention: after 90 days the sealed values and the photo are gone, the decision stays
        int[] purged = TenantContext.callWith(new TenantContext(w.tenant(), null, "it", null, null),
                () -> checkIns.purgeExpired(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(91)));
        assertThat(purged).containsExactly(2, 1);
        mvc.perform(get(BASE + "/check-ins/" + id + "/sensitive").with(as(w.reviewer()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.latitude").doesNotExist()).andExpect(jsonPath("$.purged").value(true));
        mvc.perform(get(BASE + "/check-ins/" + id + "/selfie").with(as(w.reviewer()))).andExpect(status().isGone());
        mvc.perform(get(BASE + "/me/check-ins?from=" + LocalDate.now().minusDays(1) + "&to=" + LocalDate.now()
                .plusDays(1)).with(as(w.ess()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].sensitivePurged").value(true));
    }

    @Test
    void aRequiredSelfieWithoutConsentHoldsTheCheckInForReviewAndKeepsNoPhoto() throws Exception {
        // Dev2 ta-p2-r2, D-ta-dev2-04
        World w = world("att-ci-noconsent");
        setting(w, CaptureCatalogues.MOBILE_ENABLED, "true");
        setting(w, CaptureCatalogues.SELFIE_REQUIRED, "true");
        zone(w);
        consent(w, CaptureCatalogues.CONSENT_LOCATION); // location only, no selfie consent
        String selfie = ",\"selfie\":{\"contentType\":\"image/jpeg\",\"data\":\"%s\",\"livenessPassed\":true}"
                .formatted(Base64.getEncoder().encodeToString(new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2}));
        String withPhoto = body(mobile(w, "n1", at(LAT + 0.0003, LNG) + selfie).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REVIEW"))
                .andExpect(jsonPath("$.reasons[0]").value("SELFIE_NO_CONSENT"))
                .andExpect(jsonPath("$.selfieKept").value(false)));
        // without a photo it is not refused either (the app may not take one without consent)
        mobile(w, "n2", at(LAT + 0.0003, LNG)).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REVIEW"))
                .andExpect(jsonPath("$.reasons[0]").value("SELFIE_NO_CONSENT"));
        assertThat(ADMIN.queryForList("select validation_status from att.raw_punch where tenant_id = ?", String.class,
                w.tenant())).containsOnly("REVIEW").hasSize(2);
        assertThat(ADMIN.queryForObject("select count(*) from att.punch_selfie where tenant_id = ?", Integer.class,
                w.tenant())).isZero();
        String id = JsonPath.read(withPhoto, "$.captureId");
        assertThat(ADMIN.queryForObject("""
                select selfie_id is null and integrity_flags::text like '%SELFIE_NOT_KEPT%' and review_status = 'PENDING'
                  from att.punch_capture where id = ?::uuid""", Boolean.class, id)).isTrue();
        // the manager decides
        json(w.reviewer(), post(BASE + "/check-ins/" + id + "/decision"), "{\"approve\":true,\"note\":\"Đã xác minh\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.reviewStatus").value("APPROVED"));
    }

    @Test
    void aDataSubjectRequestExportsTheCheckInsAndErasesTheSealedValues() throws Exception {
        World w = world("att-ci-dsr");
        setting(w, CaptureCatalogues.MOBILE_ENABLED, "true");
        zone(w);
        consent(w, CaptureCatalogues.CONSENT_LOCATION);
        consent(w, CaptureCatalogues.CONSENT_SELFIE);
        String selfie = ",\"selfie\":{\"contentType\":\"image/jpeg\",\"data\":\"%s\"}"
                .formatted(Base64.getEncoder().encodeToString(new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2}));
        mobile(w, "d1", at(LAT + 0.0003, LNG) + selfie).andExpect(jsonPath("$.outcome").value("ACCEPTED"));
        DataSubjectRequestHandler att = dsrHandlers.stream().filter(h -> "att".equals(h.module())).findFirst()
                .orElseThrow();
        var req = new DataSubjectRequestHandler.Request(Ids.newId(), "DSR-1", "PERSON", w.emp().personId());
        TenantContext ctx = new TenantContext(w.tenant(), null, "dsr", null, null);
        var export = TenantContext.callWith(ctx, () -> att.export(req));
        assertThat(export.status()).isEqualTo(DataSubjectRequestHandler.DONE);
        List<Map<String, Object>> rows = export.data().get("att.punch_capture");
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsEntry("latitude", LAT + 0.0003).containsEntry("ipAddress", "127.0.0.1")
                .containsKey("selfie");
        var outcome = TenantContext.callWith(ctx, () -> att.erase(req));
        assertThat(outcome.status()).isEqualTo(DataSubjectRequestHandler.RETAINED_LEGAL);
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.punch_capture where tenant_id = ? and (geo_enc is not null or ip_enc is not null)""",
                Integer.class, w.tenant())).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from att.punch_selfie where tenant_id = ? and photo_enc is not null",
                Integer.class, w.tenant())).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from att.raw_punch where tenant_id = ?", Integer.class,
                w.tenant())).isEqualTo(1); // attendance evidence kept
        var other = new DataSubjectRequestHandler.Request(Ids.newId(), "DSR-2", "PERSON", Ids.newId());
        assertThat(TenantContext.callWith(ctx, () -> att.export(other)).status())
                .isEqualTo(DataSubjectRequestHandler.NOT_APPLICABLE);
    }

    @Test
    void outsideTheZoneIsHeldForReviewAndSpoofedLocationsAreFlaggedOrRejected() throws Exception {
        World w = world("att-ci-review");
        setting(w, CaptureCatalogues.MOBILE_ENABLED, "true");
        zone(w);
        // no consent for the location: evaluated, but not kept
        String r = body(mobile(w, "o1", at(LAT + 0.01, LNG)).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REVIEW"))
                .andExpect(jsonPath("$.reasons[0]").value("OUTSIDE_ZONE"))
                .andExpect(jsonPath("$.locationKept").value(false)));
        String id = JsonPath.read(r, "$.captureId");
        assertThat(ADMIN.queryForObject("select validation_status from att.raw_punch where tenant_id = ?",
                String.class, w.tenant())).isEqualTo("REVIEW");
        Map<String, Object> cap = ADMIN.queryForMap(
                "select geo_enc, distance_m, integrity_flags::text as f from att.punch_capture where id = ?::uuid", id);
        assertThat(cap.get("geo_enc")).isNull();
        assertThat(cap.get("distance_m")).isNull();
        assertThat(cap.get("f").toString()).contains("LOCATION_NOT_KEPT");

        // the office Wi-Fi alone places it inside (GEOFENCE_OR_WIFI)
        mobile(w, "o2", at(LAT + 0.01, LNG) + ",\"bssid\":\"aa:bb:cc:00:11:22\"").andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ACCEPTED"));

        // the reviewer sees the pending one and accepts it; the employee cannot decide
        String from = LocalDate.now().minusDays(1).toString();
        String to = LocalDate.now().plusDays(1).toString();
        mvc.perform(get(BASE + "/check-ins?reviewStatus=PENDING&from=" + from + "&to=" + to).with(as(w.reviewer())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(id));
        json(w.ess(), post(BASE + "/check-ins/" + id + "/decision"), "{\"approve\":true}")
                .andExpect(status().isForbidden());
        json(w.reviewer(), post(BASE + "/check-ins/" + id + "/decision"), "{\"approve\":false}")
                .andExpect(status().isUnprocessableEntity());
        json(w.reviewer(), post(BASE + "/check-ins/" + id + "/decision"), "{\"approve\":true,\"note\":\"Gặp khách\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.reviewStatus").value("APPROVED"));
        json(w.reviewer(), post(BASE + "/check-ins/" + id + "/decision"), "{\"approve\":true}")
                .andExpect(status().isConflict());
        assertThat(ADMIN.queryForList("select validation_status from att.raw_punch where tenant_id = ?", String.class,
                w.tenant())).containsOnly("VALID");

        // NFR-ATT-009: mock provider → REVIEW by default; with the spoof action REJECT nothing is stored
        mobile(w, "s1", at(LAT, LNG) + ",\"mockLocation\":true").andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REVIEW"))
                .andExpect(jsonPath("$.reasons[0]").value("MOCK_LOCATION"));
        setting(w, CaptureCatalogues.SPOOF_ACTION, "\"REJECT\"");
        int before = ADMIN.queryForObject("select count(*) from att.raw_punch where tenant_id = ?", Integer.class,
                w.tenant());
        mobile(w, "s2", at(LAT, LNG) + ",\"rooted\":true").andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REJECTED"))
                .andExpect(jsonPath("$.reasons[0]").value("ROOTED_DEVICE"));
        assertThat(ADMIN.queryForObject("select count(*) from att.raw_punch where tenant_id = ?", Integer.class,
                w.tenant())).isEqualTo(before);
    }

    @Test
    void webCheckInFollowsTheEmployeeGroupAndIpRangeAndAnswersWithinTwoSeconds() throws Exception {
        World w = world("att-ci-web");
        String body = "{\"clientRef\":\"%s\",\"direction\":\"IN\"}";
        json(w.ess(), post(BASE + "/me/check-ins/web"), body.formatted("w0")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("checkin-channel-disabled"));
        setting(w, CaptureCatalogues.WEB_ENABLED, "true");
        setting(w, CaptureCatalogues.WEB_GROUPS, "[\"WORKER\"]");
        json(w.ess(), post(BASE + "/me/check-ins/web"), body.formatted("w0")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("web-checkin-not-allowed"));
        setting(w, CaptureCatalogues.WEB_GROUPS, "[\"STAFF\"]");
        setting(w, CaptureCatalogues.WEB_IP_RANGES, "[\"10.0.0.0/8\"]");
        json(w.ess(), post(BASE + "/me/check-ins/web"), body.formatted("w1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("REVIEW"))
                .andExpect(jsonPath("$.reasons[0]").value("IP_NOT_ALLOWED"));
        mvc.perform(post(BASE + "/me/check-ins/web").with(as(w.ess())).with(rq -> {
            rq.setRemoteAddr("10.20.30.40");
            return rq;
        }).contentType(MediaType.APPLICATION_JSON).content(body.formatted("w2"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ACCEPTED")).andExpect(jsonPath("$.channel").value("WEB"));
        // a second press within the merge window is kept as evidence but merged (BR-ATT-026)
        mvc.perform(post(BASE + "/me/check-ins/web").with(as(w.ess())).with(rq -> {
            rq.setRemoteAddr("10.20.30.40");
            return rq;
        }).contentType(MediaType.APPLICATION_JSON).content(body.formatted("w3"))).andExpect(status().isOk());
        assertThat(ADMIN.queryForList("""
                select validation_status from att.raw_punch where tenant_id = ? and source = 'WEB'
                 order by received_at""", String.class, w.tenant())).containsExactly("REVIEW", "VALID", "MERGED");

        // NFR-ATT-011: p95 of the ESS check-in <= 2 s (measured here in-process, without network)
        List<Long> ms = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            long t0 = System.nanoTime();
            mvc.perform(post(BASE + "/me/check-ins/web").with(as(w.ess())).with(rq -> {
                rq.setRemoteAddr("10.20.30.40");
                return rq;
            }).contentType(MediaType.APPLICATION_JSON).content(body.formatted("p" + i))).andExpect(status().isOk());
            ms.add((System.nanoTime() - t0) / 1_000_000);
        }
        ms.sort(Long::compare);
        long p95 = ms.get((int) Math.ceil(ms.size() * 0.95) - 1);
        System.out.println("NFR-ATT-011 web check-in p95 = " + p95 + " ms, max = " + ms.getLast() + " ms");
        assertThat(p95).isLessThanOrEqualTo(2000);
    }

    @Test
    void zonesAreValidatedAndScoped() throws Exception {
        World w = world("att-ci-zone");
        json(w.admin(), post(BASE + "/geofences"), """
                {"code":"x","name":"X","legalEntityId":"%s","latitude":21.0}""".formatted(w.le()))
                .andExpect(status().isUnprocessableEntity());
        json(w.admin(), post(BASE + "/geofences"), """
                {"code":"x","name":"X","legalEntityId":"%s","wifi":[{"bssid":"nope"}]}""".formatted(w.le()))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("invalid-bssid"));
        UUID id = zone(w);
        json(w.admin(), post(BASE + "/geofences"), """
                {"code":"HQ","name":"Dup","legalEntityId":"%s","wifi":[{"ssid":"A"}]}""".formatted(w.le()))
                .andExpect(status().isConflict());
        json(w.admin(), put(BASE + "/geofences/" + id), """
                {"version":0,"code":"HQ","name":"Trụ sở mới","legalEntityId":"%s","latitude":%s,"longitude":%s,
                 "radiusM":300,"wifi":[]}""".formatted(w.le(), LAT, LNG)).andExpect(status().isOk())
                .andExpect(jsonPath("$.radiusM").value(300)).andExpect(jsonPath("$.wifi.length()").value(0));
        TestUser other = PPL.userWith(w.tenant(), "LEGAL_ENTITY", List.of(Ids.newId()),
                AttendancePermissions.GEOFENCE_VIEW);
        mvc.perform(get(BASE + "/geofences/" + id).with(as(other))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/geofences").with(as(other))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }
}
