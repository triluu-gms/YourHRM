package vn.yourhrm.saas.api;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * SPI of the output file centre (US-SAAS-052; BR-SAAS-059 GL journals, 060 bank payment files, 062 eTax XML and the
 * unsigned e-PIT certificate). The files and their layout stay with the module that makes them (Payroll): the module
 * lists the files the caller may see, renders a file on download with its own permission checks, and is told when the
 * user marks a file uploaded to the bank / eTax / the accounting system. SaaS provides the centre: one list, step-up
 * for sensitive kinds, XSD validation of statutory XML before download, the download and upload history, and the
 * audit. Implemented by modules as Spring beans; SaaS depends on no module.
 */
public interface OutputFileProvider {

    /** Owner module, e.g. {@code pay}. */
    String module();

    List<Kind> kinds();

    /** The files of the caller's data scope matching {@code query} (newest first); out-of-scope files are absent. */
    List<OutputFile> list(Query query);

    /** The file's content, rendered by the module with its own permission checks (404 when not visible). */
    Content download(String kind, UUID id);

    /**
     * The user uploaded the file to its target on {@code upload.uploadedOn}: the module may record it natively (e.g.
     * a bank file becomes SENT). Default: nothing (the centre keeps its own record).
     */
    default void markUploaded(String kind, UUID id, Upload upload) {
    }

    /**
     * A file kind.
     *
     * @param code          e.g. {@code BANK_PAYMENT_FILE}
     * @param category      {@code BANK}, {@code GL} or {@code TAX}
     * @param permission    permission (any scope) needed to see the kind at all; the module checks the row scope
     * @param stepUp        downloading needs a step-up authenticated session (bank files)
     * @param uploadTarget  where the file goes: {@code BANK}, {@code ETAX} or {@code ACCOUNTING}
     * @param formCode      statutory template form code (BR-SAAS-052) the XML is validated against before download
     *                      when a published template of the period has an XSD; null when not a statutory XML
     * @param personalData  the file carries personal data (names, accounts, amounts): its download is a personal-data
     *                      export in the audit
     */
    record Kind(String code, String module, String nameVi, String nameEn, String category, String permission,
            boolean stepUp, String uploadTarget, String formCode, boolean personalData) {

        public Kind {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(module, "module");
            Objects.requireNonNull(permission, "permission");
        }
    }

    /** Filters of the list; null = any. {@code kinds} empty = every kind of the provider. */
    record Query(List<String> kinds, UUID legalEntityId, LocalDate periodFrom, LocalDate periodTo, int limit) {

        public Query {
            kinds = kinds == null ? List.of() : List.copyOf(kinds);
        }

        public boolean wants(String kind) {
            return kinds.isEmpty() || kinds.contains(kind);
        }
    }

    /**
     * One file as listed.
     *
     * @param period       the period the file is about (month of the run / return; payment date of a bank file)
     * @param status       the module's status, e.g. GENERATED, EXPORTED, SENT, SUBMITTED
     * @param uploadedAt   when the module itself recorded it uploaded / sent / submitted (null: not yet)
     * @param sha256       checksum the module recorded at generation / export (null when it keeps none)
     * @param reference    a human reference: run number, journal number, return period
     */
    record OutputFile(String kind, UUID id, UUID legalEntityId, String title, LocalDate period, String status,
            Instant generatedAt, Instant uploadedAt, String sha256, Integer rowCount, String reference) {
    }

    /**
     * The bytes of a file, or a short-lived link when the module stores it in the document service.
     *
     * @param period        the reporting period of the file: picks the statutory template version its XML is
     *                      validated against (null: today)
     * @param legalEntityId the employer the file belongs to (for the history and the audit)
     */
    record Content(String fileName, String mediaType, byte[] content, URI link, LocalDate period,
            UUID legalEntityId) {

        public static Content of(String fileName, String mediaType, byte[] content, LocalDate period,
                UUID legalEntityId) {
            return new Content(fileName, mediaType, content, null, period, legalEntityId);
        }

        public static Content link(String fileName, URI link, LocalDate period, UUID legalEntityId) {
            return new Content(fileName, null, null, link, period, legalEntityId);
        }
    }

    /** The user's upload record: date, target reference (bank batch / eTax transaction id), note. */
    record Upload(LocalDate uploadedOn, String reference) {
    }
}
