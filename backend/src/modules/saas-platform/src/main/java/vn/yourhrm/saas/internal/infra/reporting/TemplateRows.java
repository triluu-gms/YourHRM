package vn.yourhrm.saas.internal.infra.reporting;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.StatutoryTemplates.Field;

/** Row mapping of {@code saas.statutory_template} shared by the runtime and the back-office stores. */
public final class TemplateRows {

    static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    static final String COLUMNS = """
            id, form_code, template_version, owner_module, title_vi, title_en, output_format, valid_from, valid_to,
            field_mapping::text as field_mapping, xsd_text, legal_references::text as legal_references, status,
            content_sha256, created_at, created_by, approved_at, approved_by, published_at, published_by, version""";

    /** A template version as stored. */
    public record TemplateRow(UUID id, String formCode, String templateVersion, String ownerModule, String titleVi,
            String titleEn, String outputFormat, LocalDate validFrom, LocalDate validTo, List<Field> fields,
            String xsd, Object legalReferences, String status, String contentSha256, Instant createdAt,
            UUID createdBy, Instant approvedAt, UUID approvedBy, Instant publishedAt, UUID publishedBy,
            int version) {
    }

    private TemplateRows() {
    }

    static TemplateRow map(ResultSet rs, int n) throws SQLException {
        return new TemplateRow(rs.getObject("id", UUID.class), rs.getString("form_code"),
                rs.getString("template_version"), rs.getString("owner_module"), rs.getString("title_vi"),
                rs.getString("title_en"), rs.getString("output_format"), rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class), fields(rs.getString("field_mapping")),
                rs.getString("xsd_text"), JSON.readValue(rs.getString("legal_references"), Object.class),
                rs.getString("status"), rs.getString("content_sha256"), instant(rs, "created_at"),
                rs.getObject("created_by", UUID.class), instant(rs, "approved_at"),
                rs.getObject("approved_by", UUID.class), instant(rs, "published_at"),
                rs.getObject("published_by", UUID.class), rs.getInt("version"));
    }

    static List<Field> fields(String json) {
        return json == null ? List.of() : JSON.readValue(json, new TypeReference<List<Field>>() {
        });
    }

    public static String write(Object value) {
        return JSON.writeValueAsString(value);
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        java.sql.Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }
}
