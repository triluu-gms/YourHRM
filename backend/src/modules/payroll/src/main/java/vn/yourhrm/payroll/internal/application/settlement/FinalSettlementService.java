package vn.yourhrm.payroll.internal.application.settlement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.DocumentGeneration;
import vn.yourhrm.payroll.api.FinalSettlementStatusChanged;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.paygroup.LegalEntityWorkingDays;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.settlement.SettlementItems;
import vn.yourhrm.payroll.internal.infra.PayOutbox;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.settlement.SettlementStore;
import vn.yourhrm.payroll.internal.infra.settlement.SettlementStore.NewSettlement;
import vn.yourhrm.payroll.internal.infra.settlement.SettlementStore.Row;
import vn.yourhrm.people.api.SeparationSettlements;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Final settlements of leavers (US-PAY-087, decision P14-04; BR-PAY-077/078). Opened from People's
 * {@code TerminationScheduled} / {@code EmployeeTerminated} (or by hand), with the statutory deadline clock (termination
 * date + {@code LABOUR.FINAL_SETTLEMENT.DEADLINE_WORKING_DAYS} working days of the legal entity, [verify-legal] 14).
 * The FINAL_SETTLEMENT run pays it (leave payout, notice, severance, manual items, loans and advances in full, PIT);
 * the settlement follows the run's status and each change is published as {@code pay.FinalSettlementStatusChanged} and
 * reported to People ({@code SeparationSettlements}). A bilingual statement PDF is generated with Core's documents.
 */
@Service
public class FinalSettlementService {

    private static final Logger log = LoggerFactory.getLogger(FinalSettlementService.class);
    private static final DateTimeFormatter VN = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public record ItemView(String code, String kind, BigDecimal amount, BigDecimal taxable, String source,
            String note) {
    }

    public record SettlementView(UUID id, UUID employmentId, UUID personId, UUID legalEntityId, String employeeNo,
            LocalDate terminationDate, LocalDate lastWorkingDate, String reasonCode, String separationType,
            String initiatedBy, Integer noticeShortfallDays, LocalDate deadlineDate, boolean overdue, String status,
            UUID runId, List<ItemView> items, BigDecimal serviceMonths, BigDecimal paidServiceMonths,
            BigDecimal uiMonthsExcluded, BigDecimal severanceBasisAmount, BigDecimal severanceAmount,
            String severanceKind, UUID statementDocumentId, String statementLanguage, LocalDate paidAt, int version,
            BigDecimal severanceYears) {
    }

    /** A manual opening (no People event yet). */
    public record OpenRequest(UUID employmentId, LocalDate terminationDate, LocalDate lastWorkingDate,
            String reasonCode, String initiatedBy, Integer noticeShortfallDays) {
    }

    public record ItemRequest(String code, BigDecimal amount, String note) {
    }

    /** People's separation data. */
    public record Separation(UUID employmentId, UUID personId, UUID legalEntityId, UUID separationId,
            LocalDate terminationDate, LocalDate lastWorkingDate, String reasonCode, String separationType,
            String initiatedBy, Integer noticeShortfallDays) {
    }

    private final SettlementStore store;
    private final ProjectionStore projections;
    private final LegalEntityWorkingDays workingDays;
    private final ObjectProvider<LegalParameters> legal;
    private final ObjectProvider<SeparationSettlements> people;
    private final ObjectProvider<DocumentGeneration> documents;
    private final PayOutbox outbox;
    private final AuthorizationService authz;
    private final BusinessClock clock;
    private final JsonMapper json;
    private final PayAccess access;

    FinalSettlementService(SettlementStore store, ProjectionStore projections, LegalEntityWorkingDays workingDays,
            ObjectProvider<LegalParameters> legal, ObjectProvider<SeparationSettlements> people,
            ObjectProvider<DocumentGeneration> documents, PayOutbox outbox, AuthorizationService authz,
            BusinessClock clock, JsonMapper json, PayAccess access) {
        this.access = access;
        this.store = store;
        this.projections = projections;
        this.workingDays = workingDays;
        this.legal = legal;
        this.people = people;
        this.documents = documents;
        this.outbox = outbox;
        this.authz = authz;
        this.clock = clock;
        this.json = json;
    }

    // ============================================================================================ opening

    @PayTransactional
    public SettlementView open(OpenRequest req) {
        if (req == null || req.employmentId() == null || req.terminationDate() == null) {
            throw ApiException.unprocessable("settlement-incomplete", "employmentId and terminationDate are required");
        }
        ProfileRow p = projections.profile(req.employmentId())
                .filter(x -> access.canEmployee(PayrollPermissions.SETTLEMENT_UPDATE, x.legalEntityId(),
                        x.employmentId(), PayAccess.Window.month(req.terminationDate())))
                .orElseThrow(() -> ApiException.notFound("employment", req.employmentId()));
        if (store.current(req.employmentId()).isPresent()) {
            throw ApiException.conflict("settlement-exists", "The employment already has a final settlement");
        }
        String initiated = req.initiatedBy() == null ? null : req.initiatedBy().strip().toUpperCase(Locale.ROOT);
        UUID id = openOrRefresh(new Separation(p.employmentId(), p.personId(), p.legalEntityId(), null,
                req.terminationDate(), req.lastWorkingDate(), req.reasonCode() == null ? "OTHER" : req.reasonCode(),
                null, initiated, req.noticeShortfallDays()), true);
        return view(store.get(id, false).orElseThrow());
    }

    /** From People's separation events: opens the settlement or refreshes the open one. */
    public UUID fromPeople(Separation s) {
        return openOrRefresh(s, false);
    }

    private UUID openOrRefresh(Separation s, boolean strict) {
        LocalDate deadline = deadline(s.legalEntityId(), s.terminationDate(), strict);
        NewSettlement n = new NewSettlement(s.employmentId(), s.personId(), s.legalEntityId(), s.separationId(),
                s.terminationDate(), s.lastWorkingDate(), s.reasonCode() == null ? "OTHER" : s.reasonCode(),
                s.separationType(), s.initiatedBy(), s.noticeShortfallDays(), deadline);
        Row current = store.current(s.employmentId()).orElse(null);
        if (current != null) {
            if ("OPEN".equals(current.status()) || "CALCULATED".equals(current.status())) {
                store.refresh(current.id(), n);
            }
            return current.id();
        }
        UUID id = store.insert(n);
        changed(store.get(id, false).orElseThrow(), null);
        return id;
    }

    /** People cancelled the termination: an OPEN settlement is cancelled. */
    public boolean terminationCancelled(UUID employmentId) {
        return store.current(employmentId).filter(r -> "OPEN".equals(r.status())).map(r -> {
            store.status(r.id(), "CANCELLED", null, true);
            changed(store.get(r.id(), false).orElseThrow(), r.status());
            return true;
        }).orElse(false);
    }

    /**
     * The statutory deadline: {@code n} working days of the legal entity after the termination date. Without the legal
     * value a manual opening fails; an event-driven one uses the termination date and logs it.
     */
    LocalDate deadline(UUID le, LocalDate terminationDate, boolean strict) {
        LegalParameters lp = legal.getIfAvailable();
        BigDecimal n = lp == null ? null : lp.value(PayrollLegalKeys.FINAL_SETTLEMENT_DEADLINE_WORKING_DAYS,
                new LegalParameters.Scope(le, null), terminationDate).map(LegalParameters.Value::value)
                .map(v -> v instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(v))).orElse(null);
        if (n == null) {
            if (strict) {
                throw ApiException.unprocessable("legal-parameter-missing", "The legal parameter "
                        + PayrollLegalKeys.FINAL_SETTLEMENT_DEADLINE_WORKING_DAYS + " has no value");
            }
            log.warn("{} has no value: the final settlement deadline is the termination date",
                    PayrollLegalKeys.FINAL_SETTLEMENT_DEADLINE_WORKING_DAYS);
            return terminationDate;
        }
        int days = n.intValue();
        var wd = workingDays.between(le, terminationDate, terminationDate.plusDays(days * 3L + 31));
        LocalDate d = terminationDate;
        int counted = 0;
        while (counted < days) {
            d = d.plusDays(1);
            if (wd.isWorkingDay(d)) {
                counted++;
            }
        }
        return d;
    }

    // ============================================================================================ items

    @PayTransactional
    public SettlementView items(UUID id, List<ItemRequest> items) {
        Row r = visible(id, PayrollPermissions.SETTLEMENT_UPDATE, true);
        if (!"OPEN".equals(r.status()) && !"CALCULATED".equals(r.status())) {
            throw ApiException.conflict("settlement-not-open", "A " + r.status() + " settlement keeps its items");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> computed : items(r)) {
            if (!"MANUAL".equals(computed.get("source"))) {
                out.add(computed);
            }
        }
        for (ItemRequest i : items == null ? List.<ItemRequest>of() : items) {
            String code = i.code() == null ? "" : i.code().strip().toUpperCase(Locale.ROOT);
            String kind = SettlementItems.MANUAL.get(code);
            if (kind == null) {
                throw ApiException.unprocessable("settlement-item-unknown", "Unknown settlement item " + i.code()
                        + "; one of " + SettlementItems.MANUAL.keySet());
            }
            if (i.amount() == null || i.amount().signum() <= 0) {
                throw ApiException.unprocessable("settlement-item-amount", "Item " + code
                        + " needs a positive amount");
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", code);
            m.put("kind", kind);
            m.put("amount", i.amount());
            m.put("source", "MANUAL");
            m.put("note", i.note());
            out.add(m);
        }
        store.items(id, json.writeValueAsString(out));
        return view(store.get(id, false).orElseThrow());
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> items(Row r) {
        return r.itemsJson() == null ? List.of() : json.readValue(r.itemsJson(), List.class);
    }

    @PayTransactional
    public SettlementView cancel(UUID id, String reason) {
        Row r = visible(id, PayrollPermissions.SETTLEMENT_UPDATE, true);
        if (!"OPEN".equals(r.status())) {
            throw ApiException.conflict("settlement-not-cancellable", "Only an OPEN settlement can be cancelled");
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "Give the reason for cancelling the settlement");
        }
        store.status(id, "CANCELLED", null, true);
        changed(store.get(id, false).orElseThrow(), r.status());
        return view(store.get(id, false).orElseThrow());
    }

    // ============================================================================================ run status

    /**
     * The settlement follows its FINAL_SETTLEMENT run: CALCULATED, APPROVED, PAID, CLOSED; back to OPEN when the run
     * is reset (DRAFT, REJECTED, UNLOCKED) or cancelled. SUBMITTED keeps CALCULATED.
     */
    public void runStatusChanged(UUID settlementId, UUID runId, String runStatus) {
        Row r = store.get(settlementId, true).orElse(null);
        if (r == null || "CANCELLED".equals(r.status())) {
            return;
        }
        String next = switch (runStatus) {
            case "CALCULATED", "SUBMITTED" -> "CALCULATED";
            case "APPROVED" -> "APPROVED";
            case "PAID" -> "PAID";
            case "CLOSED" -> "CLOSED";
            default -> "OPEN";
        };
        boolean clear = "CANCELLED".equals(runStatus);
        if (next.equals(r.status()) && !clear) {
            return;
        }
        store.status(settlementId, next, clear ? null : runId, clear);
        changed(store.get(settlementId, false).orElseThrow(), r.status());
    }

    /** Publishes the change and reports it to People's settlement clock. */
    void changed(Row r, String previous) {
        UUID eventId = outbox.publish(new FinalSettlementStatusChanged(TenantContext.current().tenantId(),
                r.legalEntityId(), r.id(), r.employmentId(), r.personId(), r.terminationDate(), r.status(), previous,
                r.deadlineDate(), r.runId()));
        SeparationSettlements p = people.getIfAvailable();
        if (p != null) {
            try {
                p.finalSettlementStatusChanged(new SeparationSettlements.FinalSettlementStatus(eventId,
                        r.employmentId(), r.id(), r.status(), r.deadlineDate()));
            } catch (RuntimeException e) {
                log.warn("People did not take the final settlement status {} of {}: {}", r.status(), r.id(),
                        e.getMessage());
            }
        }
    }

    // ============================================================================================ views

    @PayTransactional(readOnly = true)
    public SettlementView get(UUID id) {
        return view(visible(id, PayrollPermissions.SETTLEMENT_VIEW, false));
    }

    @PayTransactional(readOnly = true)
    public List<SettlementView> list(UUID legalEntityId, String status) {
        List<Row> rows = store.list(legalEntityId, status == null || status.isBlank() ? null
                        : status.strip().toUpperCase(Locale.ROOT)).stream()
                .filter(r -> authz.can(PayrollPermissions.SETTLEMENT_VIEW, new AuthorizationTarget.LegalEntity(
                        r.legalEntityId())))
                .toList();
        return access.visible(rows, Row::employmentId, FinalSettlementService::window).stream().map(this::view)
                .toList();
    }

    Row visible(UUID id, String permission, boolean lock) {
        return store.get(id, lock)
                .filter(r -> access.canEmployee(permission, r.legalEntityId(), r.employmentId(), window(r)))
                .orElseThrow(() -> ApiException.notFound("final settlement", id));
    }

    /** A settlement concerns the employment in the month of the termination (BR-PAY-120, P19-01). */
    static PayAccess.Window window(Row r) {
        return PayAccess.Window.month(r.terminationDate());
    }

    SettlementView view(Row r) {
        List<ItemView> items = items(r).stream().map(m -> new ItemView((String) m.get("code"),
                (String) m.get("kind"), decimal(m.get("amount")), decimal(m.get("taxable")), (String) m.get("source"),
                (String) m.get("note"))).toList();
        boolean overdue = !List.of("PAID", "CLOSED", "CANCELLED").contains(r.status())
                && clock.today().isAfter(r.deadlineDate());
        String no = projections.profile(r.employmentId()).map(ProfileRow::employeeNo).orElse(null);
        return new SettlementView(r.id(), r.employmentId(), r.personId(), r.legalEntityId(), no, r.terminationDate(),
                r.lastWorkingDate(), r.reasonCode(), r.separationType(), r.initiatedBy(), r.noticeShortfallDays(),
                r.deadlineDate(), overdue, r.status(), r.runId(), items, r.serviceMonths(), r.paidServiceMonths(),
                r.uiMonthsExcluded(), r.severanceBasisAmount(), r.severanceAmount(), r.severanceKind(),
                r.statementDocumentId(), r.statementLanguage(), r.paidAt(), r.version(), r.severanceYears());
    }

    static BigDecimal decimal(Object v) {
        return v == null ? null : v instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(v));
    }

    // ============================================================================================ statement

    /** The settlement statement PDF in Vietnamese or English (Core's document service). */
    @PayTransactional
    public SettlementView statement(UUID id, String language) {
        Row r = visible(id, PayrollPermissions.SETTLEMENT_UPDATE, true);
        String lang = language == null || language.isBlank() ? "vi" : language.strip().toLowerCase(Locale.ROOT);
        if (!List.of("vi", "en").contains(lang)) {
            throw ApiException.unprocessable("statement-language", "The statement is in vi or en");
        }
        DocumentGeneration g = documents.getIfAvailable();
        if (g == null) {
            throw ApiException.unprocessable("document-service-unavailable", "Core's document service is not available");
        }
        boolean vi = "vi".equals(lang);
        ProfileRow p = projections.profile(r.employmentId()).orElse(null);
        Map<String, Object> data = new HashMap<>();
        data.put("employee.no", p == null ? "" : nz(p.employeeNo()));
        data.put("employee.name", p == null ? "" : nz(p.fullName()));
        data.put("settlement.termination_date", VN.format(r.terminationDate()));
        data.put("settlement.deadline_date", VN.format(r.deadlineDate()));
        data.put("settlement.status", r.status());
        StringBuilder lines = new StringBuilder();
        BigDecimal earnings = BigDecimal.ZERO;
        BigDecimal deductions = BigDecimal.ZERO;
        for (ItemView i : view(r).items()) {
            BigDecimal a = i.amount() == null ? BigDecimal.ZERO : i.amount();
            lines.append(SettlementDocuments.label(i.code(), vi)).append(": ")
                    .append("DEDUCTION".equals(i.kind()) ? "-" : "").append(money(a)).append('\n');
            if ("DEDUCTION".equals(i.kind())) {
                deductions = deductions.add(a);
            } else {
                earnings = earnings.add(a);
            }
        }
        data.put("settlement.items", lines.toString().strip());
        data.put("settlement.earnings", money(earnings));
        data.put("settlement.deductions", money(deductions));
        data.put("settlement.severance", r.severanceAmount() == null ? "0" : money(r.severanceAmount()));
        String template = vi ? SettlementDocuments.TEMPLATE_VI : SettlementDocuments.TEMPLATE_EN;
        String title = (vi ? "Bảng quyết toán nghỉ việc " : "Final settlement statement ")
                + (p == null ? "" : nz(p.employeeNo()));
        DocumentGeneration.Generated doc = g.generate(new DocumentGeneration.GenerateRequest(template,
                r.legalEntityId(), r.id(), r.personId(), title.strip(), clock.today(), data));
        store.statement(id, doc.documentId(), lang);
        return view(store.get(id, false).orElseThrow());
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String money(BigDecimal v) {
        return String.format(Locale.ROOT, "%,d", v.setScale(0, java.math.RoundingMode.HALF_UP).longValueExact())
                .replace(',', '.');
    }
}
