package vn.yourhrm.saas.internal.application.reporting;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.api.ExportAuditTrail;
import vn.yourhrm.saas.api.OutputFileProvider;
import vn.yourhrm.saas.api.OutputFileProvider.Content;
import vn.yourhrm.saas.api.OutputFileProvider.Kind;
import vn.yourhrm.saas.api.OutputFileProvider.OutputFile;
import vn.yourhrm.saas.api.StatutoryTemplates.Validation;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.reporting.OutputFileEventStore;
import vn.yourhrm.saas.internal.infra.reporting.OutputFileEventStore.EventRow;
import vn.yourhrm.saas.internal.infra.reporting.OutputFileEventStore.NewEvent;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The output file centre (US-SAAS-052; BR-SAAS-059 / 060 / 062): one place where C&B and finance download the bank
 * payment files, GL journals and tax XML / e-PIT certificates the modules generate, and record that they uploaded
 * them. The files, their layout and their row-level visibility stay with the owner module ({@link OutputFileProvider});
 * the centre adds:
 * <ul>
 * <li>kinds visible only to holders of the kind's permission; files only of the caller's scope (the module filters);</li>
 * <li>step-up authentication for sensitive kinds (bank files): 403 {@code step-up-required} otherwise;</li>
 * <li>XSD validation of statutory XML against the published template version of the file's period before it is
 * served (BR-SAAS-062): an invalid file is never downloaded, 422 {@code statutory-xml-invalid} lists every error;</li>
 * <li>the history: every download with the SHA-256 of the bytes served, every "uploaded" mark with date, target and
 * reference ({@code saas.output_file_event}), and the audit (personal-data download for files about people).</li>
 * </ul>
 */
@Service
public class OutputFileCentre {

    private static final Logger log = LoggerFactory.getLogger(OutputFileCentre.class);
    static final int MAX_LIST = 500;

    public record KindView(String code, String module, String nameVi, String nameEn, String category,
            boolean stepUp, String uploadTarget, String formCode) {
    }

    public record EventView(String action, Instant at, UUID actorId, String fileName, String sha256,
            String templateVersion, LocalDate uploadedOn, String uploadTarget, String reference, boolean stepUp) {
    }

    /**
     * A file with its centre history: {@code downloads} count, the last download, the upload mark (centre record
     * or the module's own, e.g. a bank file marked SENT).
     */
    public record FileView(KindView kind, OutputFile file, int downloads, Instant lastDownloadedAt,
            LocalDate uploadedOn, String uploadReference, List<EventView> history) {
    }

    /** A download: bytes, or a link to the document service. */
    public record Download(String fileName, String mediaType, byte[] content, URI link, String sha256) {
    }

    private final ObjectProvider<OutputFileProvider> providers;
    private final AuthorizationService authz;
    private final OutputFileEventStore events;
    private final StatutoryTemplateService templates;
    private final ObjectProvider<ExportAuditTrail> auditTrail;
    private final BusinessClock clock;
    private final TransactionTemplate saasTx;

    OutputFileCentre(ObjectProvider<OutputFileProvider> providers, AuthorizationService authz,
            OutputFileEventStore events, StatutoryTemplateService templates,
            ObjectProvider<ExportAuditTrail> auditTrail, BusinessClock clock,
            @org.springframework.beans.factory.annotation.Qualifier(SaasDb.TX)
            org.springframework.transaction.PlatformTransactionManager saasTxManager) {
        this.providers = providers;
        this.authz = authz;
        this.events = events;
        this.templates = templates;
        this.auditTrail = auditTrail;
        this.clock = clock;
        this.saasTx = new TransactionTemplate(saasTxManager);
    }

    /** The kinds the caller may see. */
    public List<KindView> kinds() {
        List<KindView> out = new ArrayList<>();
        providers.orderedStream().forEach(p -> p.kinds().stream().filter(k -> authz.hasPermission(k.permission()))
                .map(OutputFileCentre::view).forEach(out::add));
        return out;
    }

    /** The files of the visible kinds, newest first, with their centre history. */
    public List<FileView> list(List<String> kinds, UUID legalEntityId, LocalDate from, LocalDate to, Integer limit) {
        int max = limit == null ? 100 : Math.clamp(limit, 1, MAX_LIST);
        Map<String, Kind> byCode = new LinkedHashMap<>();
        List<OutputFile> files = new ArrayList<>();
        providers.orderedStream().forEach(p -> {
            List<String> visible = p.kinds().stream()
                    .filter(k -> (kinds == null || kinds.isEmpty() || kinds.contains(k.code()))
                            && authz.hasPermission(k.permission()))
                    .peek(k -> byCode.put(k.code(), k)).map(Kind::code).toList();
            if (!visible.isEmpty()) {
                files.addAll(p.list(new OutputFileProvider.Query(visible, legalEntityId, from, to, max)));
            }
        });
        files.removeIf(f -> !byCode.containsKey(f.kind()));
        files.sort(Comparator.comparing(OutputFile::generatedAt, Comparator.nullsLast(Comparator.reverseOrder())));
        List<OutputFile> page = files.size() > max ? files.subList(0, max) : files;
        Map<UUID, List<EventRow>> history = new HashMap<>();
        List<EventRow> rows = saasTx.execute(s -> events.events(page.stream().map(OutputFile::id).toList()));
        for (EventRow e : rows == null ? List.<EventRow>of() : rows) {
            history.computeIfAbsent(e.fileId(), k -> new ArrayList<>()).add(e);
        }
        List<FileView> out = new ArrayList<>();
        for (OutputFile f : page) {
            List<EventRow> h = history.getOrDefault(f.id(), List.of()).stream()
                    .filter(e -> e.fileKind().equals(f.kind())).toList();
            int downloads = (int) h.stream().filter(e -> "DOWNLOADED".equals(e.action())).count();
            Instant last = h.stream().filter(e -> "DOWNLOADED".equals(e.action())).map(EventRow::occurredAt)
                    .reduce((a, b) -> b).orElse(null);
            EventRow upload = h.stream().filter(e -> "UPLOADED".equals(e.action())).reduce((a, b) -> b)
                    .orElse(null);
            LocalDate uploadedOn = upload != null ? upload.uploadedOn()
                    : f.uploadedAt() == null ? null : LocalDate.ofInstant(f.uploadedAt(), BusinessClock.VIETNAM);
            out.add(new FileView(view(byCode.get(f.kind())), f, downloads, last, uploadedOn,
                    upload == null ? null : upload.reference(), h.stream().map(OutputFileCentre::event).toList()));
        }
        return out;
    }

    /**
     * Downloads a file: step-up for sensitive kinds ({@code stepUpEvidence} null = not step-up authenticated), the
     * module renders it with its own checks, statutory XML is validated, then the download is recorded and audited.
     */
    public Download download(String kindCode, UUID id, String stepUpEvidence) {
        Owned o = kind(kindCode);
        if (o.kind().stepUp() && stepUpEvidence == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "step-up-required", "Downloading a "
                    + o.kind().nameEn() + " needs a step-up authenticated session; re-authenticate, then retry",
                    Map.of("kind", kindCode));
        }
        Content c = o.provider().download(kindCode, id);
        String sha = null;
        String templateVersion = null;
        if (c.content() != null) {
            sha = HexFormat.of().formatHex(ReportService.sha256().digest(c.content()));
            if (o.kind().formCode() != null) {
                LocalDate period = c.period() == null ? clock.today() : c.period();
                Validation v = templates.validateXml(o.kind().formCode(), period, c.content());
                if (!v.valid()) {
                    throw ApiException.unprocessable("statutory-xml-invalid", "The " + o.kind().formCode()
                            + " XML does not match the published template " + v.version() + " ("
                            + v.problems().size() + " error(s)); correct the data and generate it again",
                            Map.of("problems", v.problems(), "formCode", o.kind().formCode(),
                                    "version", v.version()));
                }
                templateVersion = v.checked() ? v.version() : null;
            }
        } else if (c.link() == null) {
            throw new IllegalStateException("Output file " + kindCode + "/" + id + " has neither content nor link");
        }
        String hash = sha;
        String tv = templateVersion;
        saasTx.executeWithoutResult(s -> events.insert(new NewEvent(o.kind().module(), kindCode, id,
                c.legalEntityId(), "DOWNLOADED", c.fileName(), hash, c.content() == null ? null
                        : (long) c.content().length, tv, null, null, null, stepUpEvidence)));
        Map<String, String> details = new LinkedHashMap<>();
        details.put("kind", kindCode);
        details.put("fileName", c.fileName());
        if (hash != null) {
            details.put("sha256", hash);
        }
        if (tv != null) {
            details.put("templateVersion", tv);
        }
        details.put("stepUp", String.valueOf(stepUpEvidence != null));
        audit("DOWNLOAD", o.kind(), id, c.legalEntityId(), details);
        return new Download(c.fileName(), c.mediaType(), c.content(), c.link(), hash);
    }

    /** The user uploaded the file to its target (bank / eTax / accounting) on {@code uploadedOn}. */
    public FileView markUploaded(String kindCode, UUID id, LocalDate uploadedOn, String reference) {
        Owned o = kind(kindCode);
        if (uploadedOn == null || uploadedOn.isAfter(clock.today())) {
            throw ApiException.unprocessable("invalid-upload-date", "The upload date is required and cannot be in"
                    + " the future");
        }
        String ref = reference == null || reference.isBlank() ? null : reference.strip();
        if (ref != null && ref.length() > 200) {
            throw ApiException.unprocessable("invalid-reference", "The reference has at most 200 characters");
        }
        o.provider().markUploaded(kindCode, id, new OutputFileProvider.Upload(uploadedOn, ref));
        saasTx.executeWithoutResult(s -> events.insert(new NewEvent(o.kind().module(), kindCode, id, null,
                "UPLOADED", null, null, null, null, o.kind().uploadTarget(), uploadedOn, ref, null)));
        Map<String, String> details = new LinkedHashMap<>();
        details.put("kind", kindCode);
        details.put("uploadedOn", uploadedOn.toString());
        details.put("target", String.valueOf(o.kind().uploadTarget()));
        audit("MARK_UPLOADED", o.kind(), id, null, details);
        return list(List.of(kindCode), null, null, null, MAX_LIST).stream().filter(f -> f.file().id().equals(id))
                .findFirst().orElseThrow(() -> ApiException.notFound("output file", id));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private record Owned(OutputFileProvider provider, Kind kind) {
    }

    private Owned kind(String code) {
        return providers.orderedStream().flatMap(p -> p.kinds().stream().map(k -> new Owned(p, k)))
                .filter(o -> o.kind().code().equals(code) && authz.hasPermission(o.kind().permission()))
                .findFirst().orElseThrow(() -> ApiException.notFound("output file kind", code));
    }

    private void audit(String action, Kind kind, UUID id, UUID legalEntityId, Map<String, String> details) {
        ExportAuditTrail trail = auditTrail.getIfAvailable();
        if (trail == null) {
            log.warn("No export audit trail: {} of {} {} not audited", action, kind.code(), id);
            return;
        }
        trail.record(new ExportAuditTrail.Entry(action, kind.module(), "output_file", id, legalEntityId,
                "DOWNLOAD".equals(action) && kind.personalData(), details));
    }

    private static KindView view(Kind k) {
        return new KindView(k.code(), k.module(), k.nameVi(), k.nameEn(), k.category(), k.stepUp(),
                k.uploadTarget(), k.formCode());
    }

    private static EventView event(EventRow e) {
        return new EventView(e.action(), e.occurredAt(), e.actorId(), e.fileName(), e.contentSha256(),
                e.templateVersion(), e.uploadedOn(), e.uploadTarget(), e.reference(), e.stepUp());
    }
}
