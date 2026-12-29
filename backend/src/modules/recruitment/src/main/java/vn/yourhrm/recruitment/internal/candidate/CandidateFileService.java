package vn.yourhrm.recruitment.internal.candidate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.core.api.Documents.DownloadLink;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.candidate.CandidateCipher.Sealed;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.CandidateInput;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.CandidateView;
import vn.yourhrm.recruitment.internal.candidate.CvParser.ParsedCv;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.plan.PlanningCatalogues;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * CVs and other candidate files (BR-REC-021/022, C24, NFR-REC-004, BR-REC-063). The file goes to Core's document
 * service; {@code rec.candidate_file} keeps the reference. A CV is parsed at upload ({@link CvParser}); the proposal is
 * stored encrypted under the candidate key ({@code parsed_enc}, P3: it contains contacts) and changes nothing on the
 * profile until the recruiter confirms the fields ({@link #confirm}). HEALTH_CERT, JUDICIAL_RECORD and ID_SCAN are
 * sensitive: stored as {@link CandidateDocuments#SENSITIVE}, opened only with {@code rec.candidate.view_sensitive}.
 * Every download and every read of a parse proposal is audited.
 */
@Service
public class CandidateFileService {

    public static final Set<String> FILE_TYPES = Set.of("CV", "COVER_LETTER", "DEGREE", "CERTIFICATE", "HEALTH_CERT",
            "ID_SCAN", "PHOTO", "JUDICIAL_RECORD", "OFFER_LETTER", "OTHER");
    static final Set<String> SENSITIVE_TYPES = Set.of("HEALTH_CERT", "JUDICIAL_RECORD", "ID_SCAN");

    public record FileView(UUID id, String fileType, UUID documentId, String fileName, String mediaType,
            Long sizeBytes, String scanStatus, boolean sensitive, String parseStatus, BigDecimal parseConfidence,
            Instant uploadedAt, int version) {
    }

    /** The parse proposal shown to the recruiter for confirmation. */
    public record ParseProposal(UUID fileId, String parser, ParsedCv parsed) {
    }

    private final RecDb db;
    private final CandidateService candidates;
    private final CandidateCipher cipher;
    private final ObjectProvider<Documents> documents;
    private final CvParser parser;
    private final ObjectProvider<Settings> settings;
    private final AuditLog audit;
    private final AuthorizationService authz;
    private final JsonMapper json;

    public CandidateFileService(RecDb db, CandidateService candidates, CandidateCipher cipher,
            ObjectProvider<Documents> documents, CvParser parser, AuditLog audit, AuthorizationService authz,
            JsonMapper json, ObjectProvider<Settings> settings) {
        this.settings = settings;
        this.db = db;
        this.candidates = candidates;
        this.cipher = cipher;
        this.documents = documents;
        this.parser = parser;
        this.audit = audit;
        this.authz = authz;
        this.json = json;
    }

    @RecTransactional
    public FileView upload(UUID candidateId, String fileType, String fileName, String mediaType, byte[] content) {
        UUID id = store(candidateId, fileType, fileName, mediaType, content, Channel.USER).fileId();
        return list(candidateId).stream().filter(f -> f.id().equals(id)).findFirst().orElseThrow();
    }

    /** A stored candidate file and its Core document. */
    public record StoredFile(UUID fileId, UUID documentId) {
    }

    /** Who stores a file: a user on the candidate (owner check), the application intake, the candidate portal. */
    private enum Channel {
        USER, INTAKE, PORTAL
    }

    /**
     * The CV of an application the intake just took (career site, internal board, job-board import): the caller was
     * authorised by its own channel (service account, SELF scope), not on the candidate, so the document is stored
     * without the owner-record check (still validated and scanned). Returns the candidate file id.
     */
    @RecTransactional
    public UUID attachIntakeCv(UUID candidateId, String fileName, String mediaType, byte[] content) {
        return store(candidateId, "CV", fileName, mediaType, content, Channel.INTAKE).fileId();
    }

    /**
     * A scan the candidate uploaded through the candidate portal for a pre-boarding item (D-rec-dev4-03, BR-REC-048):
     * the portal link authorised the caller (no user), so, like {@link #attachIntakeCv}, the document is stored
     * without the owner-record check, still validated and antivirus-scanned by Core. Always
     * {@link CandidateDocuments#SENSITIVE} (opened only with {@code rec.candidate.view_sensitive}); never a CV and never
     * parsed. Returns the candidate file and its document.
     */
    @RecTransactional
    public StoredFile attachPortalScan(UUID candidateId, String fileType, String fileName, String mediaType,
            byte[] content) {
        if ("CV".equals(fileType)) {
            throw new IllegalArgumentException("The portal stores pre-boarding scans, not CVs");
        }
        return store(candidateId, fileType, fileName, mediaType, content, Channel.PORTAL);
    }

    private StoredFile store(UUID candidateId, String fileType, String fileName, String mediaType, byte[] content,
            Channel channel) {
        if (!FILE_TYPES.contains(fileType)) {
            throw ApiException.unprocessable("invalid-file-type", "Unknown file type " + fileType);
        }
        boolean intake = channel == Channel.INTAKE;
        boolean portal = channel == Channel.PORTAL;
        // the portal has no user: read the status without the user-dependent view
        String candidateStatus = portal ? candidates.row(candidateId).status : candidates.get(candidateId).status();
        if (!"ACTIVE".equals(candidateStatus)) {
            throw ApiException.conflict("candidate-not-active", "The candidate is " + candidateStatus);
        }
        boolean sensitive = portal || SENSITIVE_TYPES.contains(fileType);
        if (sensitive && intake) {
            throw new IllegalArgumentException("The intake attaches CVs only");
        }
        if (sensitive && !portal && !authz.hasPermission(RecruitmentPermissions.CANDIDATE_VIEW_SENSITIVE)) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "sensitive-file",
                    "Health certificates, judicial records and ID scans need the sensitive-data permission");
        }
        Documents.Upload upload = new Documents.Upload(sensitive ? CandidateDocuments.SENSITIVE
                : CandidateDocuments.FILE, candidateId, null, null, fileType, null, fileName, mediaType, content);
        DocumentView doc = intake || portal ? documents.getObject().trustedUpload(upload)
                : documents.getObject().upload(upload);
        UUID id = Ids.newId();
        byte[] parsedEnc = null;
        BigDecimal confidence = null;
        String status = "NONE";
        if ("CV".equals(fileType) && parserAllowed()) {
            ParsedCv p = parser.parse(fileName, mediaType, content);
            status = p.status();
            confidence = p.overallConfidence();
            if ("PARSED".equals(p.status())) {
                Sealed s = cipher.encrypt(CandidateService.tenant(), candidateId, "parsed", json.writeValueAsString(p));
                parsedEnc = s == null ? null : s.ciphertext();
            }
        }
        db.jdbc().sql("""
                insert into rec.candidate_file (tenant_id, id, candidate_id, file_type, document_id, is_sensitive,
                       parsed_enc, parse_confidence, parse_status, created_by, updated_by)
                values (:t, :id, :c, :type, :doc, :sens, :parsed, :conf, :st, :u, :u)""")
                .param("t", CandidateService.tenant()).param("id", id).param("c", candidateId).param("type", fileType)
                .param("doc", doc.id()).param("sens", sensitive).param("parsed", parsedEnc).param("conf", confidence)
                .param("st", status).param("u", CandidateService.user()).update();
        return new StoredFile(id, doc.id());
    }

    private boolean parserAllowed() {
        return parserAllowed(parser, settings.getIfAvailable(),
                java.time.LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")));
    }

    /**
     * NFR-REC-006: a parser in Vietnam always runs; one outside Vietnam only for a tenant that opted in
     * ({@code rec.cv_parser_cross_border_opt_in}). A missing or unreadable setting counts as "not opted in".
     */
    static boolean parserAllowed(CvParser parser, Settings settings, java.time.LocalDate today) {
        if (!parser.crossBorder()) {
            return true;
        }
        Object v;
        try {
            v = settings == null ? null
                    : settings.value(PlanningCatalogues.SETTING_CV_PARSER_CROSS_BORDER, Settings.Scope.tenant(), today);
        } catch (RuntimeException e) {
            v = null;
        }
        return v != null && Boolean.parseBoolean(v.toString());
    }

    @RecTransactional(readOnly = true)
    public List<FileView> list(UUID candidateId) {
        Documents docs = documents.getObject();
        return db.jdbc().sql("""
                select id, file_type, document_id, is_sensitive, parse_status, parse_confidence, uploaded_at, version
                  from rec.candidate_file where candidate_id = :c order by uploaded_at desc, id""")
                .param("c", candidateId).query((rs, n) -> {
                    UUID docId = rs.getObject("document_id", UUID.class);
                    var v = shownVersion(docs.find(docId).orElse(null));
                    return new FileView(rs.getObject("id", UUID.class), rs.getString("file_type"), docId,
                            v == null ? null : v.fileName(), v == null ? null : v.mediaType(),
                            v == null ? null : v.sizeBytes(), v == null ? UNKNOWN_SCAN : v.scanStatus(),
                            rs.getBoolean("is_sensitive"), rs.getString("parse_status"),
                            rs.getBigDecimal("parse_confidence"), rs.getTimestamp("uploaded_at").toInstant(),
                            rs.getInt("version"));
                }).list();
    }

    /** Scan status of a file whose Core document cannot be read (purged, or the document service is absent). */
    static final String UNKNOWN_SCAN = "UNKNOWN";

    /**
     * The version a candidate file shows (D-rec-r2-dev4-06): the document's current version, or, while no version
     * has passed the antivirus scan yet ({@code current_version_no = 0}: PENDING, INFECTED or ERROR), its latest
     * version, as the pre-boarding scan list reads it. Its {@code scanStatus} (Core: PENDING, CLEAN, INFECTED, ERROR,
     * SKIPPED) tells the UI the file is still being scanned and cannot be downloaded yet.
     */
    static Documents.DocumentVersionView shownVersion(DocumentView d) {
        if (d == null || d.versions() == null || d.versions().isEmpty()) {
            return null;
        }
        return d.versions().stream().filter(x -> d.currentVersionNo() > 0 && x.versionNo() == d.currentVersionNo())
                .findFirst()
                .orElseGet(() -> d.versions().stream()
                        .max(java.util.Comparator.comparingInt(Documents.DocumentVersionView::versionNo))
                        .orElseThrow());
    }

    /** The decrypted parse proposal of a CV (contains contacts: audited). */
    @RecTransactional(readOnly = true)
    public ParseProposal proposal(UUID candidateId, UUID fileId) {
        Map<String, Object> f = file(candidateId, fileId);
        if (!"PARSED".equals(f.get("parse_status")) && !"CONFIRMED".equals(f.get("parse_status"))) {
            throw ApiException.conflict("not-parsed", "The file has no parse result");
        }
        CandidateService.Row r = candidates.row(candidateId);
        String plain = cipher.decrypt(CandidateService.tenant(), candidateId, "parsed", (byte[]) f.get("parsed_enc"),
                r.keyVersion);
        audit.record(new BusinessAction("READ_SENSITIVE", "rec", "candidate_file", fileId, null,
                Map.of("candidateId", candidateId.toString(), "fields", "parsed_cv")));
        return new ParseProposal(fileId, parser.name(), json.readValue(plain, ParsedCv.class));
    }

    /**
     * The recruiter confirms (and corrects) the parsed fields: they are applied to the profile through the normal
     * update (duplicate checks included) and the file is CONFIRMED (BR-REC-022).
     */
    @RecTransactional
    public CandidateView confirm(UUID candidateId, UUID fileId, CandidateInput confirmed, int candidateVersion) {
        Map<String, Object> f = file(candidateId, fileId);
        if (!"PARSED".equals(f.get("parse_status"))) {
            throw ApiException.conflict("not-parsed", "Only a PARSED file can be confirmed");
        }
        CandidateView v = candidates.update(candidateId, confirmed, candidateVersion,
                authz.hasPermission(RecruitmentPermissions.COMPENSATION_VIEW));
        db.jdbc().sql("""
                update rec.candidate_file set parse_status = 'CONFIRMED', version = version + 1, updated_by = :u
                 where id = :id""").param("u", CandidateService.user()).param("id", fileId).update();
        return v;
    }

    /** A short-lived link; sensitive files need view_sensitive. Audited (BR-REC-063). */
    @RecTransactional(readOnly = true)
    public DownloadLink download(UUID candidateId, UUID fileId) {
        Map<String, Object> f = file(candidateId, fileId);
        boolean sensitive = Boolean.TRUE.equals(f.get("is_sensitive"));
        if (sensitive && !authz.hasPermission(RecruitmentPermissions.CANDIDATE_VIEW_SENSITIVE)) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "sensitive-file",
                    "Opening this file needs the sensitive-data permission");
        }
        DownloadLink link = documents.getObject().trustedLink((UUID) f.get("document_id"), null);
        audit.record(new BusinessAction("DOWNLOAD", "rec", "candidate_file", fileId, null,
                Map.of("candidateId", candidateId.toString(), "fileType", (String) f.get("file_type"),
                        "sensitive", Boolean.toString(sensitive))));
        return link;
    }

    private Map<String, Object> file(UUID candidateId, UUID fileId) {
        return db.jdbc().sql("""
                select id, file_type, document_id, is_sensitive, parse_status, parsed_enc from rec.candidate_file
                 where id = :id and candidate_id = :c""").param("id", fileId).param("c", candidateId).query()
                .listOfRows().stream().findFirst().orElseThrow(() -> ApiException.notFound("Candidate file", fileId));
    }
}
