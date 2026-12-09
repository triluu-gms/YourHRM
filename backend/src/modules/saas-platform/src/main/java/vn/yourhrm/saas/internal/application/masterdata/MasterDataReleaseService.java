package vn.yourhrm.saas.internal.application.masterdata;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.masterdata.MasterDataReleaseStore;
import vn.yourhrm.saas.internal.infra.masterdata.MasterDataReleaseStore.ReleaseRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.AdminUnit;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.AdminUnitMapping;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.Bank;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.BankBranch;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.Country;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.Keys;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.Release;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The operator flow of a global master-data release (BR-SAAS-032, US-SAAS-014/015). Core owns the store
 * ({@link MasterDataReleaseTarget}); SaaS owns the flow:
 * <ol>
 *   <li>DRAFT by a MASTER_DATA_AUTHOR: administrative units with their old→new mapping, banks and branches,
 *       countries / nationalities, edited as JSON or uploaded as Excel; effective date and a vi/en change notice.
 *       Validation and the diff against the data in Core's store are available at any time.</li>
 *   <li>Submitted (only when valid) → IN_REVIEW; a MASTER_DATA_APPROVER other than the author approves (or sends it
 *       back to DRAFT with a note): four eyes, also a CHECK on the table.</li>
 *   <li>Published by an approver other than the author: the next release number, loaded all or nothing through
 *       Core (which records it and publishes {@code core.MasterDataReleased}). A failed load is recorded on the
 *       release ({@code last_error}) and nothing is published; it can be retried.</li>
 * </ol>
 * Every step is in the platform audit chain.
 */
@Service
public class MasterDataReleaseService {

    private static final Logger log = LoggerFactory.getLogger(MasterDataReleaseService.class);
    static final Set<String> LEVELS = Set.of("PROVINCE", "DISTRICT", "COMMUNE");
    static final Set<String> MAPPING_TYPES = Set.of("MERGE", "SPLIT", "RENAME", "RECODE");

    /** The datasets of a release. */
    public record Content(List<Country> countries, List<AdminUnit> adminUnits, List<AdminUnitMapping> adminUnitMappings,
            List<Bank> banks, List<BankBranch> bankBranches) {

        public Content {
            countries = countries == null ? List.of() : List.copyOf(countries);
            adminUnits = adminUnits == null ? List.of() : List.copyOf(adminUnits);
            adminUnitMappings = adminUnitMappings == null ? List.of() : List.copyOf(adminUnitMappings);
            banks = banks == null ? List.of() : List.copyOf(banks);
            bankBranches = bankBranches == null ? List.of() : List.copyOf(bankBranches);
        }

        boolean isEmpty() {
            return countries.isEmpty() && adminUnits.isEmpty() && adminUnitMappings.isEmpty() && banks.isEmpty()
                    && bankBranches.isEmpty();
        }

        Release toRelease(long no, String title, LocalDate effective, Instant at) {
            return new Release(no, title, effective, at, countries, adminUnits, adminUnitMappings, banks,
                    bankBranches);
        }
    }

    public record Draft(String title, LocalDate effectiveDate, String noticeVi, String noticeEn, Content content) {
    }

    /** One validation finding; {@code key} identifies the row (code). */
    public record Issue(String dataset, String key, String code, String message) {
    }

    /** Per dataset: rows new to the store, rows that change it (with the changed fields), unchanged rows. */
    public record DatasetDiff(String dataset, List<String> added, Map<String, List<String>> changed, int unchanged) {
    }

    public record ReleaseView(UUID id, Long releaseNo, String title, LocalDate effectiveDate, String noticeVi,
            String noticeEn, String status, UUID createdBy, String createdByName, Instant createdAt,
            Instant submittedAt, UUID reviewedBy, Instant reviewedAt, String reviewNote, UUID publishedBy,
            Instant publishedAt, String contentSha256, Map<String, Integer> itemCounts, String lastError,
            Instant lastAttemptAt, Content content) {
    }

    private final MasterDataReleaseStore store;
    private final ObjectProvider<MasterDataReleaseTarget> target;
    private final PlatformDb platformDb;
    private final PlatformAudit audit;
    private final JsonMapper json;
    private final BusinessClock clock;
    private final TransactionTemplate tx;

    public MasterDataReleaseService(MasterDataReleaseStore store, ObjectProvider<MasterDataReleaseTarget> target,
            PlatformDb platformDb, PlatformAudit audit, JsonMapper json, BusinessClock clock,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTxManager) {
        this.store = store;
        this.target = target;
        this.platformDb = platformDb;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.tx = new TransactionTemplate(platformTxManager);
    }

    // -------------------------------------------------------------------------------------------------- drafting

    public ReleaseView create(Draft d, String operatorName) {
        UUID op = operator();
        requireHeader(d);
        UUID id = tx.execute(s -> {
            UUID r = store.insert(d.title().strip(), d.effectiveDate(), d.noticeVi(), d.noticeEn(),
                    write(d.content() == null ? empty() : d.content()), op, operatorName);
            audit.record("masterdata.ReleaseDrafted", null, Map.of("release_id", r.toString(), "title", d.title()));
            return r;
        });
        return get(id);
    }

    public ReleaseView update(UUID id, Draft d) {
        UUID op = operator();
        requireHeader(d);
        tx.executeWithoutResult(s -> {
            ReleaseRow r = draftOf(id, op);
            store.updateDraft(id, d.title().strip(), d.effectiveDate(), d.noticeVi(), d.noticeEn(),
                    write(d.content() == null ? content(r) : d.content()));
        });
        return get(id);
    }

    /** Replaces the draft's content by the datasets of an uploaded workbook. */
    public ReleaseView upload(UUID id, byte[] xlsx) {
        UUID op = operator();
        Content c = MasterDataExcel.parse(xlsx);
        tx.executeWithoutResult(s -> {
            ReleaseRow r = draftOf(id, op);
            store.updateDraft(id, r.title(), r.effectiveDate(), r.noticeVi(), r.noticeEn(), write(c));
            audit.record("masterdata.ReleaseUploaded", null, Map.of("release_id", id.toString(),
                    "counts", c.toRelease(0, null, null, null).counts()));
        });
        return get(id);
    }

    public byte[] template() {
        return MasterDataExcel.template();
    }

    public List<ReleaseView> list(String status) {
        return tx.execute(s -> store.list(status)).stream().map(this::view).toList();
    }

    public ReleaseView get(UUID id) {
        return view(tx.execute(s -> store.find(id, false))
                .orElseThrow(() -> ApiException.notFound("master-data release", id)));
    }

    public List<Issue> validation(UUID id) {
        ReleaseRow r = tx.execute(s -> store.find(id, false))
                .orElseThrow(() -> ApiException.notFound("master-data release", id));
        return validate(r.title(), r.effectiveDate(), content(r));
    }

    public List<DatasetDiff> diff(UUID id) {
        ReleaseRow r = tx.execute(s -> store.find(id, false))
                .orElseThrow(() -> ApiException.notFound("master-data release", id));
        Content c = content(r);
        Release cur = current(c);
        List<DatasetDiff> out = new ArrayList<>();
        out.add(diff("COUNTRY", c.countries(), cur.countries(), Country::code));
        out.add(diff("ADMIN_UNIT", c.adminUnits(), cur.adminUnits(), AdminUnit::code));
        out.add(diff("ADMIN_UNIT_MAPPING", c.adminUnitMappings(), cur.adminUnitMappings(),
                m -> m.oldCode() + "->" + m.newCode() + "@" + m.effectiveDate()));
        out.add(diff("BANK", c.banks(), cur.banks(), Bank::bankCode));
        out.add(diff("BANK_BRANCH", c.bankBranches(), cur.bankBranches(), b -> b.bankCode() + "/" + b.branchCode()));
        return out.stream().filter(d -> !d.added().isEmpty() || !d.changed().isEmpty() || d.unchanged() > 0).toList();
    }

    // -------------------------------------------------------------------------------------------- review, publish

    public ReleaseView submit(UUID id) {
        UUID op = operator();
        tx.executeWithoutResult(s -> {
            ReleaseRow r = draftOf(id, op);
            List<Issue> issues = validate(r.title(), r.effectiveDate(), content(r));
            if (!issues.isEmpty()) {
                throw ApiException.unprocessable("release-invalid", "The release has " + issues.size()
                        + " validation issue(s)", Map.of("issues", issues));
            }
            store.submit(id);
            audit.record("masterdata.ReleaseSubmitted", null, Map.of("release_id", id.toString()));
        });
        return get(id);
    }

    /** {@code approve}: IN_REVIEW → APPROVED; otherwise back to DRAFT with the note. Never by the author. */
    public ReleaseView review(UUID id, boolean approve, String note) {
        UUID op = operator();
        tx.executeWithoutResult(s -> {
            ReleaseRow r = store.find(id, true).orElseThrow(() -> ApiException.notFound("master-data release", id));
            if (!"IN_REVIEW".equals(r.status())) {
                throw ApiException.conflict("invalid-status", "Only a release IN_REVIEW can be reviewed (it is "
                        + r.status() + ")");
            }
            requireSecondPerson(r, op);
            if (!approve && (note == null || note.isBlank())) {
                throw ApiException.unprocessable("note-required", "Say what has to change");
            }
            store.review(id, approve ? "APPROVED" : "DRAFT", op, note);
            audit.record(approve ? "masterdata.ReleaseApproved" : "masterdata.ReleaseReturned", null,
                    Map.of("release_id", id.toString(), "note", note == null ? "" : note));
        });
        return get(id);
    }

    /**
     * Loads an APPROVED release into Core's store as the next release number. All or nothing: a failure leaves
     * Core unchanged and the release APPROVED with the error.
     */
    public ReleaseView publish(UUID id) {
        UUID op = operator();
        MasterDataReleaseTarget t = target.getIfAvailable();
        if (t == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "master-data-store-unavailable",
                    "The global master-data store is not available");
        }
        ReleaseRow r = tx.execute(s -> store.find(id, true))
                .orElseThrow(() -> ApiException.notFound("master-data release", id));
        if (!"APPROVED".equals(r.status())) {
            throw ApiException.conflict("invalid-status", "Only an APPROVED release can be published (it is "
                    + r.status() + ")");
        }
        requireSecondPerson(r, op);
        Content c = content(r);
        long no = Math.max(t.lastReleaseNo(), tx.execute(s -> store.maxReleaseNo())) + 1;
        Instant at = clock.now();
        Release release = c.toRelease(no, r.title(), r.effectiveDate(), at);
        try {
            t.load(platformDb.dataSource(), release);
        } catch (RuntimeException ex) {
            log.warn("Loading master-data release {} as no. {} failed: {}", id, no, ex.getMessage());
            tx.executeWithoutResult(s -> {
                store.loadFailed(id, ex.getMessage());
                audit.record("masterdata.ReleaseLoadFailed", null, Map.of("release_id", id.toString(),
                        "release_no", no, "error", String.valueOf(ex.getMessage())));
            });
            throw ApiException.unprocessable("release-load-failed", "The release could not be loaded; nothing was "
                    + "published: " + ex.getMessage());
        }
        String counts = json.writeValueAsString(release.counts());
        tx.executeWithoutResult(s -> {
            store.published(id, no, op, at, sha256(write(c)), counts);
            audit.record("masterdata.ReleasePublished", null, Map.of("release_id", id.toString(), "release_no", no,
                    "effective_date", r.effectiveDate().toString(), "counts", release.counts()));
        });
        return get(id);
    }

    public ReleaseView withdraw(UUID id) {
        operator();
        tx.executeWithoutResult(s -> {
            ReleaseRow r = store.find(id, true).orElseThrow(() -> ApiException.notFound("master-data release", id));
            if ("PUBLISHED".equals(r.status()) || "WITHDRAWN".equals(r.status())) {
                throw ApiException.conflict("invalid-status", "The release is already " + r.status());
            }
            store.withdraw(id);
            audit.record("masterdata.ReleaseWithdrawn", null, Map.of("release_id", id.toString()));
        });
        return get(id);
    }

    // ------------------------------------------------------------------------------------------------ validation

    List<Issue> validate(String title, LocalDate effectiveDate, Content c) {
        List<Issue> out = new ArrayList<>();
        if (title == null || title.isBlank()) {
            out.add(new Issue("RELEASE", null, "title-required", "A release needs a title"));
        }
        if (effectiveDate == null) {
            out.add(new Issue("RELEASE", null, "effective-date-required", "A release needs an effective date"));
        }
        if (c.isEmpty()) {
            out.add(new Issue("RELEASE", null, "empty-release", "The release contains no data"));
            return out;
        }
        Release cur = current(c);
        Set<String> unitCodes = new HashSet<>();
        c.adminUnits().forEach(u -> unitCodes.add(u.code()));
        cur.adminUnits().forEach(u -> unitCodes.add(u.code()));
        Set<String> bankCodes = new HashSet<>();
        c.banks().forEach(b -> bankCodes.add(b.bankCode()));
        cur.banks().forEach(b -> bankCodes.add(b.bankCode()));

        Set<String> seen = new HashSet<>();
        for (Country x : c.countries()) {
            if (x.code() == null || !x.code().matches("^[A-Z]{2}$")) {
                out.add(new Issue("COUNTRY", x.code(), "invalid-code", "Country code is ISO 3166 alpha-2 (2 letters)"));
            } else if (!seen.add(x.code())) {
                out.add(new Issue("COUNTRY", x.code(), "duplicate", "Listed twice"));
            }
            if (x.iso3() == null || !x.iso3().matches("^[A-Z]{3}$")) {
                out.add(new Issue("COUNTRY", x.code(), "invalid-iso3", "iso3 is 3 letters"));
            }
            if (blank(x.nameVi()) || blank(x.nameEn())) {
                out.add(new Issue("COUNTRY", x.code(), "name-required", "name_vi and name_en are required"));
            }
        }
        seen.clear();
        for (AdminUnit u : c.adminUnits()) {
            if (blank(u.code())) {
                out.add(new Issue("ADMIN_UNIT", null, "code-required", "Every unit needs a code"));
                continue;
            }
            if (!seen.add(u.code())) {
                out.add(new Issue("ADMIN_UNIT", u.code(), "duplicate", "Listed twice"));
            }
            if (u.level() == null || !LEVELS.contains(u.level())) {
                out.add(new Issue("ADMIN_UNIT", u.code(), "invalid-level", "level is one of " + LEVELS));
            }
            if (blank(u.nameVi())) {
                out.add(new Issue("ADMIN_UNIT", u.code(), "name-required", "name_vi is required"));
            }
            if (u.validFrom() == null) {
                out.add(new Issue("ADMIN_UNIT", u.code(), "valid-from-required", "valid_from is required"));
            } else if (u.validTo() != null && !u.validTo().isAfter(u.validFrom())) {
                out.add(new Issue("ADMIN_UNIT", u.code(), "invalid-period", "valid_to must be after valid_from"));
            }
            if (u.parentCode() != null && !unitCodes.contains(u.parentCode())) {
                out.add(new Issue("ADMIN_UNIT", u.code(), "unknown-parent", "Parent " + u.parentCode()
                        + " is neither in the release nor in the store"));
            }
            if (u.replacedByCode() != null && !unitCodes.contains(u.replacedByCode())) {
                out.add(new Issue("ADMIN_UNIT", u.code(), "unknown-successor", "Successor " + u.replacedByCode()
                        + " is neither in the release nor in the store"));
            }
        }
        seen.clear();
        for (AdminUnitMapping m : c.adminUnitMappings()) {
            String key = m.oldCode() + "->" + m.newCode();
            if (blank(m.oldCode()) || blank(m.newCode()) || !unitCodes.contains(m.oldCode())
                    || !unitCodes.contains(m.newCode())) {
                out.add(new Issue("ADMIN_UNIT_MAPPING", key, "unknown-unit",
                        "Both units must be in the release or in the store"));
            }
            if (m.effectiveDate() == null) {
                out.add(new Issue("ADMIN_UNIT_MAPPING", key, "effective-date-required", "effective_date is required"));
            }
            if (m.mappingType() == null || !MAPPING_TYPES.contains(m.mappingType())) {
                out.add(new Issue("ADMIN_UNIT_MAPPING", key, "invalid-type", "mapping_type is one of " + MAPPING_TYPES));
            }
            if (!seen.add(key + "@" + m.effectiveDate())) {
                out.add(new Issue("ADMIN_UNIT_MAPPING", key, "duplicate", "Listed twice"));
            }
        }
        seen.clear();
        for (Bank b : c.banks()) {
            if (blank(b.bankCode())) {
                out.add(new Issue("BANK", null, "code-required", "Every bank needs a bank_code"));
                continue;
            }
            if (!seen.add(b.bankCode())) {
                out.add(new Issue("BANK", b.bankCode(), "duplicate", "Listed twice"));
            }
            if (blank(b.shortName()) || blank(b.nameVi())) {
                out.add(new Issue("BANK", b.bankCode(), "name-required", "short_name and name_vi are required"));
            }
        }
        seen.clear();
        for (BankBranch b : c.bankBranches()) {
            String key = b.bankCode() + "/" + b.branchCode();
            if (blank(b.bankCode()) || !bankCodes.contains(b.bankCode())) {
                out.add(new Issue("BANK_BRANCH", key, "unknown-bank", "The bank is neither in the release nor in the store"));
            }
            if (blank(b.branchCode()) || blank(b.nameVi())) {
                out.add(new Issue("BANK_BRANCH", key, "name-required", "branch_code and name_vi are required"));
            }
            if (!seen.add(key)) {
                out.add(new Issue("BANK_BRANCH", key, "duplicate", "Listed twice"));
            }
        }
        return out;
    }

    // --------------------------------------------------------------------------------------------------- helpers

    private Release current(Content c) {
        MasterDataReleaseTarget t = target.getIfAvailable();
        if (t == null) {
            return new Release(0, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of());
        }
        Set<String> units = new HashSet<>();
        c.adminUnits().forEach(u -> {
            units.add(u.code());
            if (u.parentCode() != null) {
                units.add(u.parentCode());
            }
            if (u.replacedByCode() != null) {
                units.add(u.replacedByCode());
            }
        });
        c.adminUnitMappings().forEach(m -> {
            units.add(m.oldCode());
            units.add(m.newCode());
        });
        Set<String> banks = new HashSet<>();
        c.banks().forEach(b -> banks.add(b.bankCode()));
        c.bankBranches().forEach(b -> banks.add(b.bankCode()));
        units.remove(null);
        banks.remove(null);
        return t.current(new Keys(c.countries().stream().map(Country::code).filter(Objects::nonNull).toList(),
                units, banks, c.bankBranches().stream().map(b -> b.bankCode() + "/" + b.branchCode()).toList()));
    }

    private <T> DatasetDiff diff(String dataset, List<T> draft, List<T> current, Function<T, String> key) {
        Map<String, T> now = new HashMap<>();
        current.forEach(x -> now.put(key.apply(x), x));
        List<String> added = new ArrayList<>();
        Map<String, List<String>> changed = new LinkedHashMap<>();
        int same = 0;
        for (T x : draft) {
            String k = key.apply(x);
            T cur = now.get(k);
            if (cur == null) {
                added.add(k);
            } else if (cur.equals(x)) {
                same++;
            } else {
                changed.put(k, changedFields(cur, x));
            }
        }
        return new DatasetDiff(dataset, added, changed, same);
    }

    @SuppressWarnings("unchecked")
    private List<String> changedFields(Object before, Object after) {
        Map<String, Object> a = json.convertValue(before, Map.class);
        Map<String, Object> b = json.convertValue(after, Map.class);
        List<String> out = new ArrayList<>();
        b.forEach((k, v) -> {
            if (!Objects.equals(a.get(k), v)) {
                out.add(k);
            }
        });
        return out;
    }

    private ReleaseRow draftOf(UUID id, UUID op) {
        ReleaseRow r = store.find(id, true).orElseThrow(() -> ApiException.notFound("master-data release", id));
        if (!"DRAFT".equals(r.status())) {
            throw ApiException.conflict("invalid-status", "Only a DRAFT release can be changed (it is "
                    + r.status() + ")");
        }
        if (!r.createdBy().equals(op)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "not-the-author", "Only the author changes a draft");
        }
        return r;
    }

    private static void requireSecondPerson(ReleaseRow r, UUID op) {
        if (r.createdBy().equals(op)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "four-eyes",
                    "A release is reviewed and published by an operator other than its author");
        }
    }

    private static void requireHeader(Draft d) {
        if (d == null || blank(d.title()) || d.effectiveDate() == null) {
            throw ApiException.unprocessable("title-and-date-required", "A release needs a title and an effective date");
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static UUID operator() {
        UUID op = PlatformContext.operatorId();
        if (op == null) {
            throw new IllegalStateException("A signed-in platform operator is required");
        }
        return op;
    }

    private static Content empty() {
        return new Content(List.of(), List.of(), List.of(), List.of(), List.of());
    }

    private String write(Content c) {
        return json.writeValueAsString(c);
    }

    private Content content(ReleaseRow r) {
        return r.content() == null || r.content().isBlank() ? empty() : json.readValue(r.content(), Content.class);
    }

    @SuppressWarnings("unchecked")
    private ReleaseView view(ReleaseRow r) {
        Map<String, Integer> counts = r.itemCounts() == null ? content(r).toRelease(0, null, null, null).counts()
                : json.readValue(r.itemCounts(), Map.class);
        return new ReleaseView(r.id(), r.releaseNo(), r.title(), r.effectiveDate(), r.noticeVi(), r.noticeEn(),
                r.status(), r.createdBy(), r.createdByName(), r.createdAt(), r.submittedAt(), r.reviewedBy(),
                r.reviewedAt(), r.reviewNote(), r.publishedBy(), r.publishedAt(), r.contentSha256(), counts,
                r.lastError(), r.lastAttemptAt(), content(r));
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
