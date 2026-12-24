package vn.yourhrm.payroll.internal.infra.pitsign;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code pay.pit_certificate_sign*} (BR-PAY-059 P2) and the certificate's signature status. */
@Component
public class PitSignStore {

    public record Sign(UUID id, UUID certificateId, UUID legalEntityId, String status, String provider,
            String providerRef, String xmlSha256, String signedSha256, UUID signedDocumentId, String signerSubject,
            Instant signedAt, String message, Instant createdAt, String sodWarning) {
    }

    public record Transmission(UUID id, UUID certificateId, UUID signId, UUID legalEntityId, String kind,
            String status, String gateway, String reference, String message, Instant sentAt, Instant answeredAt) {
    }

    private final PayDb db;

    public PitSignStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------------ signatures

    public UUID insertSign(UUID certificateId, UUID legalEntityId, String provider, String xmlSha256,
            String sodWarning) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pit_certificate_sign (tenant_id, id, certificate_id, legal_entity_id, provider,
                               xml_sha256, requested_by, sod_warning)
                        values (:t, :id, :c, :le, :p, :x, :u, :sod)""")
                .param("t", tenant()).param("id", id).param("c", certificateId).param("le", legalEntityId)
                .param("p", provider).param("x", xmlSha256).param("u", actor()).param("sod", sodWarning).update();
        return id;
    }

    /** The user who issued the certificate (PAY-P2-23: SoD between issuing and signing). */
    public Optional<UUID> issuedBy(UUID certificateId) {
        return db.jdbc().sql("select created_by from pay.pit_certificate where tenant_id = :t and id = :c")
                .param("t", tenant()).param("c", certificateId)
                .query((rs, n) -> Optional.ofNullable(rs.getObject("created_by", UUID.class))).optional()
                .flatMap(x -> x);
    }

    public void updateSign(UUID id, String status, String providerRef, String signedSha256, UUID signedDocumentId,
            String signerSubject, Instant signedAt, String message) {
        db.jdbc().sql("""
                        update pay.pit_certificate_sign
                           set status = :st, provider_ref = coalesce(:ref, provider_ref), signed_sha256 = :sh,
                               signed_document_id = :doc, signer_subject = :sub, signed_at = :at, message = :m,
                               updated_at = now()
                         where tenant_id = :t and id = :id""")
                .param("st", status).param("ref", providerRef).param("sh", signedSha256).param("doc", signedDocumentId)
                .param("sub", signerSubject)
                .param("at", signedAt == null ? null : OffsetDateTime.ofInstant(signedAt, java.time.ZoneOffset.UTC))
                .param("m", message).param("t", tenant()).param("id", id).update();
    }

    /** The P1 column of the certificate: SIGNED once a signature is (BR-PAY-059 P2). */
    public void markCertificateSigned(UUID certificateId) {
        db.jdbc().sql("""
                        update pay.pit_certificate
                           set signature_status = 'SIGNED', updated_at = now(), updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id and signature_status <> 'SIGNED'""")
                .param("a", actor()).param("t", tenant()).param("id", certificateId).update();
    }

    public Optional<Sign> sign(UUID id, boolean lock) {
        return db.jdbc().sql(SIGN + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(PitSignStore::sign).optional();
    }

    public List<Sign> signsOf(UUID certificateId) {
        return db.jdbc().sql(SIGN + " where tenant_id = :t and certificate_id = :c order by created_at desc, id desc")
                .param("t", tenant()).param("c", certificateId).query(PitSignStore::sign).list();
    }

    /** The PENDING or SIGNED request of a certificate (at most one). */
    public Optional<Sign> current(UUID certificateId) {
        return db.jdbc().sql(SIGN + " where tenant_id = :t and certificate_id = :c and status in ('PENDING','SIGNED')")
                .param("t", tenant()).param("c", certificateId).query(PitSignStore::sign).optional();
    }

    public List<Sign> signsOfLegalEntity(UUID legalEntityId) {
        return db.jdbc().sql(SIGN + " where tenant_id = :t and legal_entity_id = :le order by created_at desc, id desc")
                .param("t", tenant()).param("le", legalEntityId).query(PitSignStore::sign).list();
    }

    // ------------------------------------------------------------------------------------------------ transmissions

    public UUID insertTransmission(UUID certificateId, UUID signId, UUID legalEntityId, String kind, String status,
            String gateway, String reference, String message) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pit_certificate_sign_transmission (tenant_id, id, certificate_id, sign_id,
                               legal_entity_id, kind, status, gateway, reference, message, answered_at, sent_by)
                        values (:t, :id, :c, :s, :le, :k, :st, :g, :ref, :m,
                                case when :st = 'SENT' then null else clock_timestamp() end, :u)""")
                .param("t", tenant()).param("id", id).param("c", certificateId).param("s", signId)
                .param("le", legalEntityId).param("k", kind).param("st", status).param("g", gateway)
                .param("ref", reference).param("m", message).param("u", actor()).update();
        return id;
    }

    public void answerTransmission(UUID id, String status, String message) {
        db.jdbc().sql("""
                        update pay.pit_certificate_sign_transmission
                           set status = :st, message = coalesce(:m, message),
                               answered_at = case when :st = 'SENT' then null else clock_timestamp() end
                         where tenant_id = :t and id = :id""")
                .param("st", status).param("m", message).param("t", tenant()).param("id", id).update();
    }

    public Optional<Transmission> transmission(UUID id, boolean lock) {
        return db.jdbc().sql(TRANSMISSION + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(PitSignStore::transmission).optional();
    }

    public List<Transmission> transmissionsOf(UUID certificateId) {
        return db.jdbc().sql(TRANSMISSION + " where tenant_id = :t and certificate_id = :c order by sent_at desc, id desc")
                .param("t", tenant()).param("c", certificateId).query(PitSignStore::transmission).list();
    }

    public List<Transmission> transmissionsOfLegalEntity(UUID legalEntityId) {
        return db.jdbc().sql(TRANSMISSION + " where tenant_id = :t and legal_entity_id = :le"
                        + " order by sent_at desc, id desc")
                .param("t", tenant()).param("le", legalEntityId).query(PitSignStore::transmission).list();
    }

    // ------------------------------------------------------------------------------------------------ mapping

    private static final String SIGN = """
            select id, certificate_id, legal_entity_id, status, provider, provider_ref, xml_sha256, signed_sha256,
                   signed_document_id, signer_subject, signed_at, message, created_at, sod_warning
              from pay.pit_certificate_sign""";

    private static final String TRANSMISSION = """
            select id, certificate_id, sign_id, legal_entity_id, kind, status, gateway, reference, message, sent_at,
                   answered_at
              from pay.pit_certificate_sign_transmission""";

    private static Instant instant(ResultSet rs, String c) throws SQLException {
        OffsetDateTime t = rs.getObject(c, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static Sign sign(ResultSet rs, int n) throws SQLException {
        return new Sign(rs.getObject("id", UUID.class), rs.getObject("certificate_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getString("status"), rs.getString("provider"),
                rs.getString("provider_ref"), rs.getString("xml_sha256"), rs.getString("signed_sha256"),
                rs.getObject("signed_document_id", UUID.class), rs.getString("signer_subject"),
                instant(rs, "signed_at"), rs.getString("message"), instant(rs, "created_at"),
                rs.getString("sod_warning"));
    }

    private static Transmission transmission(ResultSet rs, int n) throws SQLException {
        return new Transmission(rs.getObject("id", UUID.class), rs.getObject("certificate_id", UUID.class),
                rs.getObject("sign_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("kind"), rs.getString("status"), rs.getString("gateway"), rs.getString("reference"),
                rs.getString("message"), instant(rs, "sent_at"), instant(rs, "answered_at"));
    }
}
