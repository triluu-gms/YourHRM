package vn.yourhrm.people.internal.application.expense;

import static vn.yourhrm.people.internal.application.expense.ExpenseSupport.actor;
import static vn.yourhrm.people.internal.application.expense.ExpenseSupport.tenant;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Finance export of approved expense lines whose type routes to FINANCE_EXPORT (BR-PPL-112; file in Phase 1, an
 * accounting API is Phase 2, R2-01). One batch per legal entity and currency; a line is exported once.
 */
@Service
public class ExpenseExportService {

    public record PendingLine(UUID lineId, UUID claimId, String claimNo, String employeeNo, String employeeName,
            UUID legalEntityId, LocalDate expenseDate, String expenseTypeCode, String glAccountCode,
            String description, String invoiceNo, String invoiceSeries, LocalDate invoiceDate, String sellerTaxCode,
            BigDecimal amount, BigDecimal vatAmount, BigDecimal reimbursedAmount, String currencyCode,
            UUID costCentreId, String batchNo) {
    }

    public record BatchView(UUID id, String batchNo, UUID legalEntityId, int lineCount, BigDecimal totalAmount,
            String currencyCode, Instant exportedAt) {
    }

    private static final String LINES = """
            select l.id, c.id as claim_id, c.claim_no, e.employee_no, p.full_name, c.legal_entity_id, l.expense_date,
                   t.code as type_code, t.gl_account_code, l.description, l.invoice_no, l.invoice_series,
                   l.invoice_date, l.seller_tax_code, l.amount, l.vat_amount, l.amount - l.offset_amount as reimbursed,
                   c.currency_code, c.cost_centre_id, b.batch_no
              from hr.expense_line l
              join hr.expense_claim c on c.tenant_id = l.tenant_id and c.id = l.claim_id
              join hr.expense_type t on t.tenant_id = l.tenant_id and t.id = l.expense_type_id
              join hr.employment e on e.tenant_id = c.tenant_id and e.id = c.employment_id
              join hr.person p on p.tenant_id = c.tenant_id and p.id = c.person_id
              left join hr.expense_export_batch b on b.tenant_id = l.tenant_id and b.id = l.export_batch_id
              left join lateral (select x.org_unit_id, x.location_id from hr.assignment x
                    where x.tenant_id = e.tenant_id and x.employment_id = e.id
                      and x.assignment_type = 'PRIMARY' and x.superseded_at is null
                    order by (x.valid_during @> cast(:asOf as date)) desc, x.valid_from desc limit 1) pa on true""";

    private final HrDb db;
    private final EmployeeAccess access;
    private final ExpenseSupport support;
    private final BusinessClock clock;

    public ExpenseExportService(HrDb db, EmployeeAccess access, ExpenseSupport support, BusinessClock clock) {
        this.db = db;
        this.access = access;
        this.support = support;
        this.clock = clock;
    }

    /** Approved FINANCE_EXPORT lines not exported yet, in the caller's {@code hr.expense.export} scope. */
    @HrTransactional(readOnly = true)
    public List<PendingLine> pending(UUID legalEntityId, String currency) {
        LocalDate today = clock.today();
        var scope = access.scope(PeoplePermissions.EXPENSE_EXPORT, today, "s");
        return db.jdbc().sql(LINES + " " + """
                         where l.tenant_id = :t and c.status = 'APPROVED' and l.route = 'FINANCE_EXPORT'
                           and l.reimbursement_status = 'PENDING'
                           and (cast(:le as uuid) is null or c.legal_entity_id = :le) and c.currency_code = :cur
                           and""" + " " + scope.sql() + " order by c.claim_no, l.line_no")
                .param("t", tenant()).param("le", legalEntityId).param("cur", ExpenseSupport.currency(currency))
                .param("asOf", today).params(scope.params()).query((rs, n) -> pending(rs)).list();
    }

    /** Exports the pending lines into a new batch; the lines are marked EXPORTED. */
    @HrTransactional
    public BatchView export(UUID legalEntityId, String currency) {
        String cur = ExpenseSupport.currency(currency);
        List<PendingLine> lines = pending(legalEntityId, cur);
        if (lines.isEmpty()) {
            throw ApiException.unprocessable("nothing-to-export", "No approved expense line waits for the export");
        }
        UUID id = Ids.newId();
        BigDecimal total = lines.stream().map(PendingLine::reimbursedAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        db.jdbc().sql("""
                        insert into hr.expense_export_batch (tenant_id, id, batch_no, legal_entity_id, line_count,
                               total_amount, currency_code, exported_by)
                        values (:t, :id, :no, :le, :n, :tot, :cur, :actor)""")
                .param("t", tenant()).param("id", id)
                .param("no", support.nextNo("hr.expense_export_batch", "batch_no", "XCP", clock.today()))
                .param("le", legalEntityId).param("n", lines.size()).param("tot", total).param("cur", cur)
                .param("actor", actor()).update();
        db.jdbc().sql("""
                        update hr.expense_line set reimbursement_status = 'EXPORTED', export_batch_id = :b,
                               updated_by = :actor where tenant_id = :t and id in (:ids)""")
                .param("b", id).param("actor", actor()).param("t", tenant())
                .param("ids", lines.stream().map(PendingLine::lineId).toList()).update();
        return batch(id);
    }

    @HrTransactional(readOnly = true)
    public List<BatchView> batches() {
        return db.jdbc().sql("select * from hr.expense_export_batch where tenant_id = :t order by exported_at desc")
                .param("t", tenant()).query((rs, n) -> batch(rs)).list();
    }

    @HrTransactional(readOnly = true)
    public BatchView batch(UUID id) {
        return db.jdbc().sql("select * from hr.expense_export_batch where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> batch(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Expense export batch", id));
    }

    /** The batch file (CSV, UTF-8 with BOM for Excel); lines outside the caller's scope are not listed. */
    @HrTransactional(readOnly = true)
    public String csv(UUID batchId) {
        BatchView b = batch(batchId);
        LocalDate today = clock.today();
        var scope = access.scope(PeoplePermissions.EXPENSE_EXPORT, today, "s");
        List<PendingLine> lines = db.jdbc().sql(LINES + " where l.tenant_id = :t and l.export_batch_id = :b and "
                        + scope.sql() + " order by c.claim_no, l.line_no")
                .param("t", tenant()).param("b", batchId).param("asOf", today).params(scope.params())
                .query((rs, n) -> pending(rs)).list();
        StringBuilder out = new StringBuilder("﻿");
        out.append("batch_no,claim_no,employee_no,employee_name,expense_date,expense_type,gl_account,description,"
                + "invoice_no,invoice_series,invoice_date,seller_tax_code,amount,vat_amount,reimbursed_amount,"
                + "currency,cost_centre_id\n");
        for (PendingLine l : lines) {
            out.append(String.join(",", csv(b.batchNo()), csv(l.claimNo()), csv(l.employeeNo()),
                    csv(l.employeeName()), str(l.expenseDate()), csv(l.expenseTypeCode()), csv(l.glAccountCode()),
                    csv(l.description()), csv(l.invoiceNo()), csv(l.invoiceSeries()), str(l.invoiceDate()),
                    csv(l.sellerTaxCode()), str(l.amount()), str(l.vatAmount()), str(l.reimbursedAmount()),
                    csv(l.currencyCode()), str(l.costCentreId()))).append('\n');
        }
        return out.toString();
    }

    private static String str(Object o) {
        return o == null ? "" : o instanceof BigDecimal d ? d.toPlainString() : o.toString();
    }

    /** CSV cell; a leading formula character is neutralised (CSV injection). */
    static String csv(String s) {
        if (s == null) {
            return "";
        }
        String v = s.matches("^[=+\\-@].*") ? "'" + s : s;
        return v.contains(",") || v.contains("\"") || v.contains("\n") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }

    private static PendingLine pending(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new PendingLine(rs.getObject("id", UUID.class), rs.getObject("claim_id", UUID.class),
                rs.getString("claim_no"), rs.getString("employee_no"), rs.getString("full_name"),
                rs.getObject("legal_entity_id", UUID.class), ExpenseSupport.date(rs, "expense_date"),
                rs.getString("type_code"), rs.getString("gl_account_code"), rs.getString("description"),
                rs.getString("invoice_no"), rs.getString("invoice_series"), ExpenseSupport.date(rs, "invoice_date"),
                rs.getString("seller_tax_code"), rs.getBigDecimal("amount"), rs.getBigDecimal("vat_amount"),
                rs.getBigDecimal("reimbursed"), rs.getString("currency_code"),
                rs.getObject("cost_centre_id", UUID.class), rs.getString("batch_no"));
    }

    private static BatchView batch(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new BatchView(rs.getObject("id", UUID.class), rs.getString("batch_no"),
                rs.getObject("legal_entity_id", UUID.class), rs.getInt("line_count"),
                rs.getBigDecimal("total_amount"), rs.getString("currency_code"),
                ExpenseSupport.instant(rs, "exported_at"));
    }
}
