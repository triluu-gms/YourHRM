package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.attendance.internal.infra.AttCipher;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * P2C Dev3 (BR-SAAS-018): every pii:P3 / sealed column of {@code att} is covered by a contributor that gives the
 * clear value back to the tenant's own export, and rows of another tenant are never returned.
 */
class AttendanceExportContributorsIT extends TaPhase2Dev4Base {

    @Autowired
    List<TenantExportContributor> contributors;

    @Autowired
    AttCipher cipher;

    TenantExportContributor of(String table) {
        List<TenantExportContributor> list = contributors.stream().filter(c -> c.table().equals(table)).toList();
        assertThat(list).as(table).hasSize(1);
        return list.getFirst();
    }

    static <T> T export(UUID tenant, java.util.concurrent.Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "export", null, null), op);
    }

    @Test
    void theSealedColumnsOfAttAreExportedInClearForTheOwnTenantOnly() throws Exception {
        // coverage: every column commented pii:P3 in att has a contributor
        List<String> p3 = ADMIN.queryForList("""
                select c.table_schema || '.' || c.table_name || '.' || c.column_name
                  from information_schema.columns c
                  join pg_catalog.pg_class t on t.relname = c.table_name
                  join pg_catalog.pg_namespace n on n.oid = t.relnamespace and n.nspname = c.table_schema
                 where c.table_schema = 'att' and t.relkind in ('r', 'p')
                   and col_description(t.oid, c.ordinal_position) like 'pii:P3%'""", String.class);
        Set<String> covered = contributors.stream().filter(c -> c.table().startsWith("att."))
                .flatMap(c -> c.columns().stream().map(col -> c.table() + "." + col)).collect(Collectors.toSet());
        assertThat(p3).isNotEmpty();
        assertThat(covered).containsAll(p3);

        World w = world("att-p2c-export");
        World other = world("att-p2c-export-x");
        ADMIN.update("update att.leave_type set requires_attachment = false where tenant_id = ? and code = 'SICK'",
                w.tenant());
        UUID sick = leave(w, w.ess(), """
                {"leaveTypeCode":"SICK","startDate":"%s","endDate":"%s","siClaim":{"certificateType":"C65",
                 "certificateNo":"SO123456789","diagnosisCategory":"J10","treatmentType":"OUTPATIENT"}}"""
                .formatted(MON, MON.plusDays(1)));

        var leaves = export(w.tenant(), () -> of("att.leave_request").values(w.tenant(), List.of(sick)));
        assertThat(leaves).containsOnlyKeys(sick);
        assertThat(leaves.get(sick)).containsEntry("si_certificate_no_enc", "SO123456789")
                .containsEntry("si_diagnosis_category_enc", "J10").containsEntry("child_id_enc", null);
        // another tenant asking for the row gets nothing
        assertThat(export(other.tenant(), () -> of("att.leave_request").values(other.tenant(), List.of(sick))))
                .isEmpty();

        // a check-in with sealed GPS / IP and a selfie
        UUID person = w.emp().personId();
        UUID capture = UUID.randomUUID();
        UUID selfie = UUID.randomUUID();
        byte[] photo = "fake-jpeg".getBytes(StandardCharsets.UTF_8);
        export(w.tenant(), () -> {
            var geo = cipher.encrypt(w.tenant(), person, "att.punch_capture.geo", "{\"lat\":21.02,\"lng\":105.85}");
            var ip = cipher.encrypt(w.tenant(), person, "att.punch_capture.ip", "203.0.113.7");
            var pic = cipher.encryptBytes(w.tenant(), person, "att.punch_selfie.photo", photo);
            ADMIN.update("""
                    insert into att.punch_capture (tenant_id, id, employment_id, person_id, channel, client_ref, outcome,
                           geo_enc, ip_enc, key_version, purge_after)
                    values (?, ?, ?, ?, 'MOBILE', 'exp-1', 'REJECTED', ?, ?, ?, ?)""", w.tenant(), capture, w.e(),
                    person, geo.ciphertext(), ip.ciphertext(), geo.keyVersion(), LocalDate.now().plusDays(30));
            ADMIN.update("""
                    insert into att.punch_selfie (tenant_id, id, capture_id, person_id, content_type, byte_size,
                           photo_enc, key_version, retain_until)
                    values (?, ?, ?, ?, 'image/jpeg', ?, ?, ?, ?)""", w.tenant(), selfie, capture, person, photo.length,
                    pic.ciphertext(), pic.keyVersion(), LocalDate.now().plusDays(30));
            return null;
        });

        var caps = export(w.tenant(), () -> of("att.punch_capture").values(w.tenant(), List.of(capture)));
        assertThat(caps.get(capture)).containsEntry("geo_enc", "{\"lat\":21.02,\"lng\":105.85}")
                .containsEntry("ip_enc", "203.0.113.7");
        Map<String, Object> pic = export(w.tenant(),
                () -> of("att.punch_selfie").values(w.tenant(), List.of(selfie))).get(selfie);
        assertThat(pic).containsEntry("photo_enc", Base64.getEncoder().encodeToString(photo));
        assertThat(export(other.tenant(), () -> of("att.punch_capture").values(other.tenant(), List.of(capture))))
                .isEmpty();
        assertThat(export(w.tenant(), () -> of("att.raw_punch").values(w.tenant(), List.of(capture)))).isEmpty();
    }
}
