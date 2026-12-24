package vn.yourhrm.payroll.internal.application.si;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendanceResults;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.paygroup.LegalEntityWorkingDays;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.paygroup.PayCalendarPlanner.WorkingDays;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.application.siretro.SiRetroService;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.SalaryVersion;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.si.SiDeclarationStore;
import vn.yourhrm.payroll.internal.infra.si.SiDeclarationStore.Declaration;
import vn.yourhrm.payroll.internal.infra.si.SiDeclarationStore.Line;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore;
import vn.yourhrm.people.api.StatutoryIdentities;
import vn.yourhrm.people.api.StatutoryIdentities.Identity;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * VSS declarations of a legal entity's month (BR-PAY-047, US-PAY-065/066), files the customer uploads through its
 * own I-VAN (R2-01):
 * <ul>
 * <li><b>D02-LT</b> (increase / decrease / adjust): the month's state of every employment compared with the previous
 * month's. A hire is an increase (TM) from the first month it contributes; a termination a decrease (GH) from the
 * first month it no longer does; a month reaching the threshold of days without work and pay a decrease (KL), a
 * maternity month a decrease (TS), the return an increase (ON); a change of the declared SI salary an adjustment (DC).
 * The state of a month comes from Payroll's SI history when the month is posted, else from the projections (salary,
 * participation) and the Attendance Result (days without work and pay, maternity), the working days outside the
 * employment counting as days without work.</li>
 * <li><b>TK1-TS</b>: the participants without an SI number yet (registration), flagged when 30 days after the
 * hire have passed.</li>
 * </ul>
 * A declaration can be regenerated until it is exported; after that a new one (next sequence) holds only the lines not
 * declared yet. The export is an Excel file built on demand with the identities from People (a sensitive read per
 * person); it is not stored. Plan codes and form versions are legal-pack values ({@code VSS.*}, [verify-legal]).
 * Needs {@code pay.si.declaration} on the legal entity.
 */
@Service
public class SiDeclarationService {

    public static final String D02_LT = "D02_LT";
    public static final String TK1_TS = "TK1_TS";
    /** Form versions by form code: {@code {"D02_LT": "...", "TK1_TS": "..."}}. */
    static final String FORM_VERSION_KEY = "VSS.FORM_VERSION";
    /** Plan codes of D02-LT by change (TM, GH, KL, TS, ON, DC); optional, defaults below. */
    static final String PLAN_CODES_KEY = "VSS.D02_LT.PLAN_CODES";
    static final Map<String, String> DEFAULT_PLANS = Map.of("HIRE", "TM", "TERMINATION", "GH", "UNPAID", "KL",
            "MATERNITY", "TS", "RETURN", "ON", "SALARY_CHANGE", "DC");
    private static final Set<String> DEFAULT_TYPES = new LinkedHashSet<>(List.of("SI", "HI", "UI", "OA_OD"));

    public record LineView(int lineNo, UUID employmentId, String employeeNo, String fullName, String changeType,
            String planCode, LocalDate fromMonth, LocalDate toMonth, BigDecimal oldBasis, BigDecimal newBasis,
            List<String> insuranceTypes, String reasonCode) {
    }

    public record DeclarationView(UUID id, UUID legalEntityId, String siUnitCode, LocalDate month, String formCode,
            String formVersion, int seqNo, String status, int lineCount, java.time.Instant exportedAt,
            List<LineView> lines, List<String> notes) {
    }

    /** A month's state of one employment. */
    record State(boolean employed, boolean participating, Set<String> types, BigDecimal basis, String status) {

        boolean contributes() {
            return employed && participating && "CONTRIBUTE".equals(status);
        }
    }

    private final SiDeclarationStore store;
    private final SiLedgerStore ledger;
    private final ProjectionStore projections;
    private final PayGroupStore groups;
    private final LegalEntityWorkingDays workingDays;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;
    private final ObjectProvider<LegalEntityProfiles> profiles;
    private final ObjectProvider<AttendanceResults> attendance;
    private final ObjectProvider<StatutoryIdentities> identities;
    private final PayAccess access;
    /** BR-PAY-048 (Dev3 pay-p2): confirmed retroactive SI adjustments listed on the D02-LT of their month. */
    private final SiRetroService retro;

    SiDeclarationService(SiDeclarationStore store, SiLedgerStore ledger, ProjectionStore projections,
            PayGroupStore groups, LegalEntityWorkingDays workingDays, AuthorizationService authz,
            ObjectProvider<LegalParameters> legal, ObjectProvider<LegalEntityProfiles> profiles,
            ObjectProvider<AttendanceResults> attendance, ObjectProvider<StatutoryIdentities> identities,
            PayAccess access, SiRetroService retro) {
        this.retro = retro;
        this.access = access;
        this.store = store;
        this.ledger = ledger;
        this.projections = projections;
        this.groups = groups;
        this.workingDays = workingDays;
        this.authz = authz;
        this.legal = legal;
        this.profiles = profiles;
        this.attendance = attendance;
        this.identities = identities;
    }

    // ------------------------------------------------------------------------------------------ API

    @PayTransactional(readOnly = true)
    public List<DeclarationView> list(UUID legalEntityId, LocalDate month) {
        scope(legalEntityId);
        return store.declarations(legalEntityId, month == null ? null : month.withDayOfMonth(1)).stream()
                .map(d -> view(d, false, List.of())).toList();
    }

    @PayTransactional(readOnly = true)
    public DeclarationView get(UUID id) {
        Declaration d = store.declaration(id).orElseThrow(() -> ApiException.notFound("SI declaration", id));
        scope(d.legalEntityId());
        return view(d, true, List.of());
    }

    /** Generates (or regenerates) the form of the month. */
    @PayTransactional
    public DeclarationView generate(UUID legalEntityId, LocalDate month, String formCode) {
        scope(legalEntityId);
        String form = formCode == null ? D02_LT : formCode.strip().toUpperCase(Locale.ROOT);
        if (!D02_LT.equals(form) && !TK1_TS.equals(form)) {
            throw ApiException.unprocessable("invalid-form", "The form is D02_LT or TK1_TS");
        }
        if (month == null) {
            throw ApiException.unprocessable("month-required", "The month is required");
        }
        LocalDate m = month.withDayOfMonth(1);
        LegalEntityProfiles.Profile le = Optional.ofNullable(profiles.getIfAvailable())
                .flatMap(p -> p.asOf(legalEntityId, m.plusMonths(1).minusDays(1)))
                .orElseThrow(() -> ApiException.notFound("Legal entity", legalEntityId));
        if (le.siUnitCode() == null || le.siUnitCode().isBlank()) {
            throw ApiException.unprocessable("si-unit-code-missing", "The legal entity has no VSS unit code");
        }
        String version = formVersion(legalEntityId, form, m);
        List<String> notes = new ArrayList<>();
        List<Line> lines = D02_LT.equals(form) ? d02(legalEntityId, m, notes) : tk1(legalEntityId, m, notes);

        Optional<Declaration> latest = store.latest(legalEntityId, m, form);
        UUID id;
        if (latest.isPresent() && List.of("DRAFT", "GENERATED").contains(latest.get().status())) {
            id = latest.get().id();
        } else {
            if (latest.isPresent()) {
                Set<String> declared = new HashSet<>();
                for (Declaration d : store.declarations(legalEntityId, m)) {
                    if (d.formCode().equals(form) && d.exportedAt() != null) {
                        store.lines(d.id()).forEach(l -> declared.add(key(l)));
                    }
                }
                List<Line> fresh = lines.stream().filter(l -> !declared.contains(key(l))).toList();
                lines = renumber(fresh);
                notes.add("previous-declaration-exported: only new lines");
            }
            id = store.insert(legalEntityId, le.siUnitCode(), m, form, version, store.nextSeq(legalEntityId, m, form),
                    "DRAFT");
        }
        store.replaceLines(id, lines, version, le.siUnitCode());
        return view(store.declaration(id).orElseThrow(), true, notes);
    }

    /** The Excel file of a declaration; marks it EXPORTED. Not stored (it holds P3 identifiers). */
    @PayTransactional
    public byte[] export(UUID id) {
        Declaration d = store.declaration(id).orElseThrow(() -> ApiException.notFound("SI declaration", id));
        scope(d.legalEntityId());
        if ("CANCELLED".equals(d.status()) || "DRAFT".equals(d.status())) {
            throw ApiException.conflict("declaration-not-generated", "Generate the declaration before exporting it");
        }
        List<Line> lines = store.lines(id);
        // the file carries every employee: only a user who may see all of them gets it (BR-PAY-120, P19-02)
        access.requireAll(lines, Line::employmentId, l -> PayAccess.Window.month(d.month()), "declaration file");
        Set<UUID> persons = new LinkedHashSet<>();
        lines.forEach(l -> persons.add(l.personId()));
        StatutoryIdentities ids = identities.getIfAvailable();
        Map<UUID, Identity> who = ids == null ? Map.of() : ids.identities(persons, "pay." + d.formCode(),
                d.legalEntityId());
        byte[] file = workbook(d, lines, who);
        // US-PAY-121: the file must match the VSS template of its form version before it leaves the system
        List<String> errors = SiFileTemplate.check(file, SiFileTemplate.parse(value(d.legalEntityId(),
                SiFileTemplate.key(d.formCode()), d.month()).orElse(null)), d.formCode(), d.formVersion());
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable("file-template-mismatch", "The " + d.formCode() + " file does not match"
                    + " its template: " + errors.getFirst(), Map.of("errors", errors));
        }
        store.markExported(id, sha256(file));
        if (D02_LT.equals(d.formCode())) {
            retro.declared(d.legalEntityId(), d.month(), id); // Dev3 pay-p2 (BR-PAY-048)
        }
        return file;
    }

    // ------------------------------------------------------------------------------------------ D02-LT

    List<Line> d02(UUID le, LocalDate m, List<String> notes) {
        LocalDate prev = m.minusMonths(1);
        Map<String, String> plans = plans(le, m);
        BigDecimal threshold = decimal(le, PayrollLegalKeys.INSURANCE_EXEMPT_NONWORK_DAYS, m)
                .orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing", "Legal parameter "
                        + PayrollLegalKeys.INSURANCE_EXEMPT_NONWORK_DAYS + " is not defined"));
        WorkingDays wd = workingDays.between(le, prev.minusDays(1), m.plusMonths(2));
        List<Line> out = new ArrayList<>();
        for (ProfileRow p : projections.profilesOf(le, prev, m.plusMonths(1).minusDays(1))) {
            State sp = state(p, prev, threshold, wd, notes);
            State sm = state(p, m, threshold, wd, notes);
            if (!sm.participating() && !sp.participating()) {
                continue;
            }
            List<String> types = List.copyOf(sm.participating() ? sm.types() : sp.types());
            boolean hired = !p.hireDate().isBefore(m) && !p.hireDate().isAfter(end(m));
            boolean terminated = p.endDate() != null && !p.endDate().isBefore(m) && !p.endDate().isAfter(end(m));
            if (hired) {
                LocalDate from = sm.contributes() ? m : m.plusMonths(1);
                out.add(line(p, "INCREASE", plans.get("HIRE"), from, null, null, sm.basis(), types, "HIRE"));
            } else if (terminated) {
                LocalDate from = sm.contributes() ? m.plusMonths(1) : m;
                out.add(line(p, "DECREASE", plans.get("TERMINATION"), from, null, sp.basis(), null, types,
                        "TERMINATION"));
            } else if (sm.employed() && sp.employed()) {
                if ("EXEMPT".equals(sm.status()) && !"EXEMPT".equals(sp.status())) {
                    out.add(line(p, "DECREASE", plans.get("MATERNITY"), m, null, sm.basis(), null, types,
                            "MATERNITY"));
                } else if ("NO_CONTRIBUTION".equals(sm.status()) && "CONTRIBUTE".equals(sp.status())) {
                    out.add(line(p, "DECREASE", plans.get("UNPAID"), m, m, sm.basis(), null, types, "UNPAID"));
                } else if (sm.contributes() && !"CONTRIBUTE".equals(sp.status()) && sp.participating()) {
                    out.add(line(p, "INCREASE", plans.get("RETURN"), m, null, null, sm.basis(), types, "RETURN"));
                } else if (sm.contributes() && sp.contributes() && sm.basis() != null && sp.basis() != null
                        && sm.basis().compareTo(sp.basis()) != 0) {
                    out.add(line(p, sm.basis().compareTo(sp.basis()) > 0 ? "ADJUST_UP" : "ADJUST_DOWN",
                            plans.get("SALARY_CHANGE"), m, null, sp.basis(), sm.basis(), types, "SALARY_CHANGE"));
                }
            }
        }
        // Dev3 pay-p2 (BR-PAY-048): confirmed retroactive SI adjustments of past months
        for (var l : retro.declarationLines(le, m)) {
            out.add(new Line(null, 0, l.employmentId(), l.personId(), l.changeType(), l.planCode(), l.fromMonth(),
                    l.toMonth(), l.oldBasis(), l.newBasis(), l.insuranceTypes(), l.reasonCode()));
        }
        return renumber(out);
    }

    /** The state of an employment in a month: Payroll's SI history when posted, else the projections. */
    State state(ProfileRow p, LocalDate m, BigDecimal threshold, WorkingDays wd, List<String> notes) {
        LocalDate end = end(m);
        LocalDate first = p.hireDate().isAfter(m) ? p.hireDate() : m;
        LocalDate last = p.endDate() != null && p.endDate().isBefore(end) ? p.endDate() : end;
        boolean employed = !first.isAfter(last);
        Set<String> types = new LinkedHashSet<>();
        var parts = projections.participations(p.employmentId(), m, end);
        if (parts.isEmpty()) {
            types.addAll(DEFAULT_TYPES);
            if (!notes.contains("insurance-participation-unknown")) {
                notes.add("insurance-participation-unknown");
            }
        } else {
            parts.stream().filter(x -> "PARTICIPATING".equals(x.status())).forEach(x -> types.add(x.insuranceType()));
        }
        boolean participating = types.contains("SI") || types.contains("HI") || types.contains("UI");
        if (!employed) {
            return new State(false, participating, types, null, "NONE");
        }
        // Payroll's own history first
        var posted = ledger.current(p.employmentId(), m, "SI");
        if (posted.isPresent() && !"NOT_PARTICIPATING".equals(posted.get().status())) {
            return new State(true, participating, types, posted.get().basisAmount(), posted.get().status());
        }
        BigDecimal basis = basis(p.employmentId(), last);
        long monthWorking = count(wd, m, end);
        long employedWorking = count(wd, first, last);
        BigDecimal nonWork = BigDecimal.valueOf(monthWorking - employedWorking);
        BigDecimal maternity = BigDecimal.ZERO;
        var period = groups.periodOf(p.employmentId(), last);
        AttendanceResults api = attendance.getIfAvailable();
        if (period.isPresent() && api != null) {
            var results = projections.currentAttResults(period.get().payGroupId(), period.get().periodStart(),
                    p.employmentId());
            if (!results.isEmpty()) {
                BigDecimal attNonWork = BigDecimal.ZERO;
                for (AttendanceResults.Line l : api.lines(results.getFirst().attResultId())) {
                    if (!p.employmentId().equals(l.employmentId()) || l.retro()) {
                        continue;
                    }
                    if ("SI_NONWORK_DAYS".equals(l.category())) {
                        attNonWork = attNonWork.add(l.quantity());
                    } else if (l.category().startsWith("SI_LEAVE_DAYS.MATERNITY")) {
                        maternity = maternity.add(l.quantity());
                    }
                }
                nonWork = nonWork.max(attNonWork);
            }
        }
        String status = maternity.signum() > 0 && maternity.compareTo(threshold) >= 0 ? "EXEMPT"
                : nonWork.compareTo(threshold) >= 0 ? "NO_CONTRIBUTION" : "CONTRIBUTE";
        return new State(true, participating, types, basis, status);
    }

    /** Declared SI salary of the version in force on {@code day}: the declared amount, else base + SI allowances. */
    private BigDecimal basis(UUID employmentId, LocalDate day) {
        List<SalaryVersion> v = projections.salaries(employmentId, day, day);
        if (v.isEmpty()) {
            return null;
        }
        SalaryVersion s = v.getLast();
        if (s.siSalaryAmount() != null) {
            return s.siSalaryAmount();
        }
        BigDecimal b = s.baseSalaryAmount();
        for (Map<String, Object> a : s.allowances()) {
            if (Boolean.TRUE.equals(a.get("is_in_si_salary")) && a.get("amount") != null) {
                b = b.add(new BigDecimal(a.get("amount").toString()));
            }
        }
        return b;
    }

    // ------------------------------------------------------------------------------------------ TK1-TS

    List<Line> tk1(UUID le, LocalDate m, List<String> notes) {
        List<ProfileRow> rows = projections.profilesOf(le, m, end(m)).stream()
                .filter(p -> !p.hireDate().isAfter(end(m))).toList();
        Map<UUID, ProfileRow> byPerson = new LinkedHashMap<>();
        for (ProfileRow p : rows) {
            var parts = projections.participations(p.employmentId(), m, end(m));
            boolean si = parts.isEmpty() || parts.stream().anyMatch(x -> "SI".equals(x.insuranceType())
                    && "PARTICIPATING".equals(x.status()));
            if (si) {
                byPerson.putIfAbsent(p.personId(), p);
            }
        }
        StatutoryIdentities ids = identities.getIfAvailable();
        if (ids == null) {
            throw ApiException.conflict("people-unavailable", "People's identity data is not available");
        }
        Map<UUID, Identity> who = ids.identities(byPerson.keySet(), "pay.TK1_TS", le);
        List<Line> out = new ArrayList<>();
        for (ProfileRow p : byPerson.values()) {
            Identity i = who.get(p.personId());
            if (i == null || (i.siNumber() != null && !i.siNumber().isBlank())) {
                continue;
            }
            boolean overdue = p.hireDate().plusDays(30).isBefore(end(m));
            out.add(line(p, "INCREASE", "TK1", p.hireDate().withDayOfMonth(1), null, null, basis(p.employmentId(),
                    end(m)), List.of("SI", "HI", "UI"), overdue ? "REGISTRATION_OVERDUE" : "REGISTRATION"));
        }
        if (out.stream().anyMatch(l -> "REGISTRATION_OVERDUE".equals(l.reasonCode()))) {
            notes.add("registration-overdue: 30 days after the hire have passed for some participants");
        }
        return renumber(out);
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static Line line(ProfileRow p, String change, String plan, LocalDate from, LocalDate to,
            BigDecimal oldBasis, BigDecimal newBasis, List<String> types, String reason) {
        return new Line(null, 0, p.employmentId(), p.personId(), change, plan, from, to, oldBasis, newBasis,
                types.isEmpty() ? List.of("SI") : types, reason);
    }

    private static List<Line> renumber(List<Line> lines) {
        List<Line> out = new ArrayList<>();
        int n = 1;
        for (Line l : lines) {
            out.add(new Line(l.id(), n++, l.employmentId(), l.personId(), l.changeType(), l.planCode(),
                    l.fromMonth(), l.toMonth(), l.oldBasis(), l.newBasis(), l.insuranceTypes(), l.reasonCode()));
        }
        return out;
    }

    private static String key(Line l) {
        return l.employmentId() + "|" + l.changeType() + "|" + l.planCode() + "|" + l.fromMonth();
    }

    private static LocalDate end(LocalDate m) {
        return m.plusMonths(1).minusDays(1);
    }

    private static long count(WorkingDays wd, LocalDate from, LocalDate to) {
        long n = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (wd.isWorkingDay(d)) {
                n++;
            }
        }
        return n;
    }

    private String formVersion(UUID le, String form, LocalDate m) {
        Object v = value(le, FORM_VERSION_KEY, m).orElse(null);
        if (v instanceof Map<?, ?> map && map.get(form) != null) {
            return map.get(form).toString();
        }
        throw ApiException.unprocessable("form-version-missing", "Legal parameter " + FORM_VERSION_KEY
                + " has no version of " + form);
    }

    private Map<String, String> plans(UUID le, LocalDate m) {
        Map<String, String> out = new HashMap<>(DEFAULT_PLANS);
        if (value(le, PLAN_CODES_KEY, m).orElse(null) instanceof Map<?, ?> map) {
            map.forEach((k, v) -> out.put(String.valueOf(k), String.valueOf(v)));
        }
        return out;
    }

    private Optional<Object> value(UUID le, String key, LocalDate asOf) {
        LegalParameters lp = legal.getIfAvailable();
        return lp == null ? Optional.empty()
                : lp.value(key, new LegalParameters.Scope(le, null), asOf).map(LegalParameters.Value::value);
    }

    private Optional<BigDecimal> decimal(UUID le, String key, LocalDate asOf) {
        return value(le, key, asOf).map(v -> new BigDecimal(v.toString()));
    }

    private void scope(UUID legalEntityId) {
        if (legalEntityId == null || !authz.can(PayrollPermissions.SI_DECLARATION,
                new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("Legal entity", legalEntityId);
        }
    }

    private DeclarationView view(Declaration d, boolean withLines, List<String> notes) {
        List<LineView> lines = null;
        if (withLines) {
            Map<UUID, ProfileRow> profilesById = new HashMap<>();
            // lines of confidential employees are left out; the count stays (BR-PAY-120, P19-02)
            lines = access.visible(store.lines(d.id()), Line::employmentId, l -> PayAccess.Window.month(d.month()))
                    .stream().map(l -> {
                ProfileRow p = profilesById.computeIfAbsent(l.employmentId(),
                        e -> projections.profile(e).orElse(null));
                return new LineView(l.lineNo(), l.employmentId(), p == null ? null : p.employeeNo(),
                        p == null ? null : p.fullName(), l.changeType(), l.planCode(), l.fromMonth(), l.toMonth(),
                        l.oldBasis(), l.newBasis(), l.insuranceTypes(), l.reasonCode());
            }).toList();
        }
        return new DeclarationView(d.id(), d.legalEntityId(), d.siUnitCode(), d.month(), d.formCode(),
                d.formVersion(), d.seqNo(), d.status(), d.lineCount(), d.exportedAt(), lines, notes);
    }

    private byte[] workbook(Declaration d, List<Line> lines, Map<UUID, Identity> who) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet(d.formCode());
            Row meta = sh.createRow(0);
            meta.createCell(0).setCellValue("Mã đơn vị");
            meta.createCell(1).setCellValue(d.siUnitCode());
            meta.createCell(2).setCellValue("Tháng");
            meta.createCell(3).setCellValue(d.month().toString().substring(0, 7));
            meta.createCell(4).setCellValue("Mẫu");
            meta.createCell(5).setCellValue(d.formCode() + " " + d.formVersion());
            String[] head = {"STT", "Họ và tên", "Mã số BHXH", "Ngày sinh", "Giới tính", "Quốc tịch",
                "Số CCCD/Hộ chiếu", "Mã số thuế", "Nơi KCB ban đầu", "Phương án", "Từ tháng", "Đến tháng",
                "Mức lương cũ", "Mức lương mới", "Loại bảo hiểm", "Lý do"};
            Row h = sh.createRow(2);
            for (int i = 0; i < head.length; i++) {
                h.createCell(i).setCellValue(head[i]);
            }
            int r = 3;
            for (Line l : lines) {
                Identity i = who.get(l.personId());
                Row row = sh.createRow(r++);
                row.createCell(0).setCellValue(String.valueOf(l.lineNo()));
                row.createCell(1).setCellValue(i == null ? "" : i.fullName());
                row.createCell(2).setCellValue(i == null || i.siNumber() == null ? "" : i.siNumber());
                row.createCell(3).setCellValue(i == null || i.birthDate() == null ? "" : i.birthDate().toString());
                row.createCell(4).setCellValue(i == null || i.genderCode() == null ? "" : i.genderCode());
                row.createCell(5).setCellValue(i == null || i.nationalityCode() == null ? "" : i.nationalityCode());
                row.createCell(6).setCellValue(i == null || i.nationalId() == null ? "" : i.nationalId());
                row.createCell(7).setCellValue(i == null || i.taxCode() == null ? "" : i.taxCode());
                row.createCell(8).setCellValue(i == null || i.hiFacilityCode() == null ? "" : i.hiFacilityCode());
                row.createCell(9).setCellValue(l.planCode() == null ? "" : l.planCode());
                row.createCell(10).setCellValue(l.fromMonth().toString().substring(0, 7));
                row.createCell(11).setCellValue(l.toMonth() == null ? "" : l.toMonth().toString().substring(0, 7));
                if (l.oldBasis() != null) {
                    row.createCell(12).setCellValue(l.oldBasis().toPlainString());
                }
                if (l.newBasis() != null) {
                    row.createCell(13).setCellValue(l.newBasis().toPlainString());
                }
                row.createCell(14).setCellValue(String.join(",", l.insuranceTypes()));
                row.createCell(15).setCellValue(l.reasonCode() == null ? "" : l.reasonCode());
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("The declaration file could not be built", e);
        }
    }

    private static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
