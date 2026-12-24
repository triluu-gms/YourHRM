package vn.yourhrm.payroll.api;

/**
 * Permission codes owned by Payroll (registered through Payroll's {@code PermissionCatalogue}; owner module
 * {@code pay}, so every code starts with {@code pay.}).
 */
public final class PayrollPermissions {

    private PayrollPermissions() {
    }

    /** The pay component catalogue and its effective-dated versions (BR-PAY-001/004, US-PAY-009). */
    public static final String COMPONENT_VIEW = "pay.component.view";

    /**
     * Create and change pay components, deactivate / reactivate them, and create, change, supersede, activate and
     * retire their versions (BR-PAY-001/004/012).
     */
    public static final String COMPONENT_UPDATE = "pay.component.update";

    /** Formulas and the lookup tables they read (BR-PAY-005, US-PAY-001..007). */
    public static final String FORMULA_VIEW = "pay.formula.view";

    /** Create and change formulas and lookup tables, and publish and retire their versions (BR-PAY-004/005). */
    public static final String FORMULA_UPDATE = "pay.formula.update";

    /** Pay groups and their pay calendars (BR-PAY-008/009, US-PAY-018..020); scoped by legal entity. */
    public static final String PAYGROUP_VIEW = "pay.paygroup.view";

    /** Create and change pay groups, including their standard-day method (BR-PAY-008/009). */
    public static final String PAYGROUP_UPDATE = "pay.paygroup.update";

    /**
     * Assign employments to pay groups by hand (override with a reason), cancel an override and apply the assignment
     * rules to unassigned employments (BR-PAY-085, US-PAY-021).
     */
    public static final String PAYGROUP_ASSIGN = "pay.paygroup.assign";

    /**
     * Mark a pay group confidential and keep its named users, the only ones who see its runs, results, bank files and
     * GL journals (US-PAY-109, BR-PAY-120); scoped by the group's legal entity.
     */
    public static final String PAYGROUP_CONFIDENTIAL = "pay.paygroup.confidential";

    /** Generate and publish the pay calendar of a pay group ({@code pay.PayCalendarPublished}, US-PAY-019). */
    public static final String CALENDAR_PUBLISH = "pay.calendar.publish";

    /**
     * Pay scales, their steps and grade bands (IF-PAY-P-02, US-PAY-015) and the contract allowance list (IF-PAY-P-01,
     * US-PAY-016). Company pay data (P2), always on (R2-18).
     */
    public static final String COMPENSATION_VIEW = "pay.compensation.view";

    /** Create and change pay scales, steps and grade bands (US-PAY-015). */
    public static final String COMPENSATION_UPDATE = "pay.compensation.update";

    /**
     * Calculate one employee for a pay period without a run, and see the amounts (US-PAY-043, BR-PAY-020): salaries,
     * insurance and PIT of the employments of the legal entities in scope (P2 data).
     */
    public static final String SIMULATION_RUN = "pay.simulation.run";

    /** See the SI contribution history and years of contribution of employees (US-PAY-064): amounts, P2. */
    public static final String SI_VIEW = "pay.si.view";

    /** Adjust the SI contribution history and load its opening balance (US-PAY-064, ADR-0037). */
    public static final String SI_UPDATE = "pay.si.update";

    /** Prepare, export and reconcile the VSS declarations D02-LT / TK1-TS / C12-TS (BR-PAY-047). */
    public static final String SI_DECLARATION = "pay.si.declaration";

    /**
     * See the PIT of employees (BRD 04 §4.4): withholdings, the monthly PIT report, year-to-date statements, the
     * residency recalculation and 183-day reports (amounts, P2).
     */
    public static final String PIT_VIEW = "pay.pit.view";

    /** Maintain casual payees, their payments and the 08/CK-TNCN commitments (BR-PAY-054/055). */
    public static final String PIT_UPDATE = "pay.pit.update";

    /**
     * Employee self-service of PIT, read only (granted with SELF scope): one's own withholding certificates, annual
     * income summary, applied dependant deductions, 08/CK-TNCN commitments and finalisation-authorisation status
     * (BR-PAY-104). Former employees keep it (decision P20-05).
     */
    public static final String PIT_SELF = "pay.pit.self";

    /**
     * Employee self-service of PIT, submissions (granted with SELF scope): submit or withdraw one's own 08/CK-TNCN
     * commitment and authorise, decline or withdraw the PIT finalisation authorisation (BR-PAY-055/058). Active
     * employees only (ESS role, decision P20-05).
     */
    public static final String PIT_SUBMIT_SELF = "pay.pit_submit.self";

    /**
     * Prepare and export the PIT filings of a legal entity: 05/KK-TNCN, the 05/QTT-TNCN finalisation and the
     * withholding certificates (BR-PAY-056..059): issuing, cancelling and replacing a certificate. Signing it is
     * {@link #PIT_SIGN} (decision PAY-P2-23).
     */
    public static final String PIT_DECLARATION = "pay.pit.declaration";

    /** See the variable inputs of a period (BR-PAY-029, US-PAY-052): amounts, P2. */
    public static final String INPUT_VIEW = "pay.input.view";

    /** Enter, import and roll back variable inputs (BR-PAY-029, US-PAY-052). */
    public static final String INPUT_UPDATE = "pay.input.update";

    /** Bank file templates (US-PAY-099, BR-PAY-110): see them and render their sample file. */
    public static final String BANKFILE_VIEW = "pay.bankfile.view";

    /** Create versions of bank file templates and activate / deactivate them (tenant-wide configuration). */
    public static final String BANKFILE_UPDATE = "pay.bankfile.update";

    /**
     * Generate, see and download the bank payment files of an approved run (US-PAY-100, BR-PAY-110): account
     * numbers are masked on screen and in clear only in the downloaded file; scoped by the run's legal entity.
     */
    public static final String BANKFILE_GENERATE = "pay.bankfile.generate";

    /** GL mappings (US-PAY-101, BR-PAY-113): see them, the unmapped components and a journal preview. */
    public static final String GL_VIEW = "pay.gl.view";

    /** Map pay components to GL accounts per legal entity (or tenant-wide). */
    public static final String GL_UPDATE = "pay.gl.update";

    /**
     * Generate the GL journal of an approved run and export it as CSV / Excel for the ERP (US-PAY-102, BR-PAY-113);
     * scoped by the run's legal entity.
     */
    public static final String GL_EXPORT = "pay.gl.export";

    /** Run the daily pay calendar reminders by hand (until the job scheduler exists); tenant-wide scope only. */
    public static final String REMINDER_RUN = "pay.reminder.run";

    /** View the retention classes of payroll records with their years (US-PAY-113, BR-PAY-123); by legal entity. */
    public static final String RETENTION_VIEW = "pay.retention.view";

    /**
     * Archive the result lines of frozen runs older than 36 months (US-PAY-113, D-03); tenant-wide scope only, until
     * the SaaS retention scheduler runs it as a job.
     */
    public static final String RETENTION_ARCHIVE = "pay.retention.archive";

    /**
     * See the reports of the payroll nightly job (run vs T&amp;A hold reconciliation, archiving, retention review;
     * BR-PAY-084, BR-PAY-123); tenant-wide scope only. Holders are notified when a report has incidents.
     */
    public static final String JOB_VIEW = "pay.job.view";

    /** Run the payroll nightly job now for the tenant (BR-PAY-084, BR-PAY-123); tenant-wide scope only. */
    public static final String JOB_RUN = "pay.job.run";

    /** See employee loans and advances, their schedule, ledger and balances (BR-PAY-091, US-PAY-089/090): P2. */
    public static final String LOAN_VIEW = "pay.loan.view";

    /**
     * Create loans and advances and submit them for approval, pause and resume them, record early repayments,
     * write them off (BR-PAY-091, US-PAY-089) and load their opening balance {@code OB_LOAN} (US-PAY-105).
     */
    public static final String LOAN_UPDATE = "pay.loan.update";

    /** Employee self-service (SELF scope): one's own loan and advance balances and movements (US-PAY-090). */
    public static final String LOAN_SELF = "pay.loan.self";

    /** See deduction orders (court orders, damage compensation, other deductions) and their recoveries. */
    public static final String DEDUCTION_VIEW = "pay.deduction.view";

    /** Enter, change, pause, resume and cancel deduction orders (BR-PAY-092/093, US-PAY-091/092). */
    public static final String DEDUCTION_UPDATE = "pay.deduction.update";

    /**
     * Load the payroll year-to-date opening balance {@code OB_YTD_PAYROLL} and see the opening-balance
     * reconciliation report of a legal entity (BR-PAY-122, US-PAY-103/106): amounts, P2.
     */
    public static final String OPENING_LOAD = "pay.opening.load";

    /** Sign off the payroll opening balances of a legal entity on behalf of the customer (US-PAY-106). */
    public static final String OPENING_SIGNOFF = "pay.opening.signoff";

    /**
     * Run the payroll golden pack against a draft legal pack version and see its verifications (US-PAY-120, P17-02):
     * synthetic scenarios only, no employee data.
     */
    public static final String GOLDEN_VERIFY = "pay.golden.verify";

    /** Sign off (approve or reject) the golden-pack verification of a legal pack version as payroll consultant. */
    public static final String GOLDEN_SIGNOFF = "pay.golden.signoff";

    /** See payroll runs, their results, exception and change reports (US-PAY-027..041): amounts, P2. */
    public static final String RUN_VIEW = "pay.run.view";

    /** Create, calculate, recalculate, cancel and delete payroll runs, and defer input changes to retro. */
    public static final String RUN_UPDATE = "pay.run.update";

    /** Submit a calculated run for approval (acquires the T&amp;A close holds), withdraw it, release its holds. */
    public static final String RUN_SUBMIT = "pay.run.submit";

    /**
     * Request the unlock of an APPROVED run (privileged, BR-PAY-071); applied only after a second person approves the
     * request in Core's workflow ({@code pay.RUN_UNLOCK}).
     */
    public static final String RUN_UNLOCK = "pay.run.unlock";

    /** Mark an approved run paid and close it (US-PAY-040). */
    public static final String RUN_PAY = "pay.run.pay";

    /** See the payslips of approved runs, their content, PDF and deliveries (US-PAY-093..097): amounts, P2. */
    public static final String PAYSLIP_VIEW = "pay.payslip.view";

    /**
     * Issue the payslips of an approved run and (re)generate their PDFs, publish the payslips that are due and
     * e-mail or re-send them (US-PAY-093/094/096).
     */
    public static final String PAYSLIP_SEND = "pay.payslip.send";

    /**
     * Employee self-service of payslips (granted with SELF scope): one's own published payslips and their PDF, the
     * payslip password and the delivery preference (BR-PAY-101/102/104). Downloading the PDF through Core also needs
     * {@link #PAYSLIP_VIEW} with SELF scope (decision P15-02).
     */
    public static final String PAYSLIP_SELF = "pay.payslip.self";

    /**
     * Payslip printing (US-PAY-097, BR-PAY-103): marks payslips to be printed and creates the print batches of a run
     * (one unencrypted PDF per pay group) for the employees without ESS or e-mail. Scope: legal entity (decision P15-05).
     */
    public static final String PAYSLIP_PRINT = "pay.payslip.print";

    /** See final settlements of leavers, their items, deadline and statement (US-PAY-087/088): amounts, P2. */
    public static final String SETTLEMENT_VIEW = "pay.settlement.view";

    /**
     * Open, change (manual items) and cancel final settlements of leavers and generate their statement
     * (US-PAY-087/088); the settlement run itself is calculated, submitted and paid with the run permissions.
     */
    public static final String SETTLEMENT_UPDATE = "pay.settlement.update";

    // Dev2 pay-p2 ---------------------------------------------------------------------------------------------------

    /**
     * Request the reversal of a PAID or CLOSED run (BR-PAY-079): a CORRECTION run with the opposite results, applied
     * only after a second person approves the request in Core's workflow ({@code pay.RUN_REVERSAL}).
     */
    public static final String RUN_REVERSE = "pay.run.reverse";

    /** See the configurable blockers of the payroll close (BR-PAY-080). */
    public static final String CLOSE_RULE_VIEW = "pay.close_rule.view";

    /** Configure the blockers of the payroll close, tenant-wide or per legal entity (BR-PAY-080). */
    public static final String CLOSE_RULE_UPDATE = "pay.close_rule.update";

    /** See the 13th-month / Tết bonus rules and their eligibility lists (BR-PAY-070/077, R2-14): amounts, P2. */
    public static final String BONUS_RULE_VIEW = "pay.bonus_rule.view";

    /**
     * Configure the 13th-month / Tết bonus rules, compute their eligibility lists and enter the amounts as BONUS
     * variable inputs (BR-PAY-070/077, R2-14).
     */
    public static final String BONUS_RULE_UPDATE = "pay.bonus_rule.update";
    // end Dev2 pay-p2

    // Dev1 pay-p2 (BR-PAY-006/011/013/029/114/124) -----------------------------------------------------------------

    /**
     * Try a formula (text or version) on one employee and pay period and see the intermediate values and the effect
     * on the pay lines (BR-PAY-006); nothing is stored. Scope: the employment's legal entity.
     */
    public static final String FORMULA_TRIAL = "pay.formula.trial";

    /** Apply the Vietnamese starter template (components, formulas, structures, GL mapping) to the tenant (BR-PAY-011). */
    public static final String TEMPLATE_APPLY = "pay.template.apply";

    /** See the exchange-rate policies of foreign-currency salaries and the rates runs used (BR-PAY-013). */
    public static final String FX_VIEW = "pay.fx.view";

    /** Configure the exchange-rate policies of foreign-currency salaries (BR-PAY-013). */
    public static final String FX_UPDATE = "pay.fx.update";

    /**
     * The pay cost estimate (BR-PAY-124, IF-PAY-P-15): gross from net or net from gross and the employer cost of a
     * hypothetical salary; no employee data. Always on (R2-18), granted with the offer / simulation roles.
     */
    public static final String ESTIMATE_RUN = "pay.estimate.run";

    /** Push variable inputs through the API (BR-PAY-029 P2): SaaS API clients, idempotent batches. */
    public static final String INPUT_API = "pay.input.api";

    /** See cost allocation rules and the allocation of a run's employee cost (BR-PAY-114). */
    public static final String COSTALLOC_VIEW = "pay.costalloc.view";

    /** Configure cost allocation rules (percent / project time) and allocate a run's employee cost (BR-PAY-114). */
    public static final String COSTALLOC_UPDATE = "pay.costalloc.update";

    // Dev3 pay-p2: statutory SI / PIT (BR-PAY-048, 049, 059 P2, 063, 064)

    /** Detect, record, confirm and dismiss retroactive SI adjustments with late-payment interest (BR-PAY-048). */
    public static final String SI_RETRO = "pay.si_retro.manage";

    /** See the SI liabilities of a legal entity: payable, paid, outstanding, interest, employee arrears (BR-PAY-049). */
    public static final String SI_DEBT_VIEW = "pay.si_debt.view";

    /** Record SI payments to VSS and employee SI arrears and their recovery (BR-PAY-049). */
    public static final String SI_DEBT_UPDATE = "pay.si_debt.update";

    /** Record the income of a previous employer in the tax year for the PIT finalisation (BR-PAY-063). */
    public static final String PIT_PRIOR_INCOME = "pay.pit_prior.update";

    /** Choose how retro pay is taxed per legal entity and see the origin-month recalculations (BR-PAY-064). */
    public static final String PIT_RETRO = "pay.pit_retro.configure";

    /**
     * Sign PIT withholding certificates digitally and transmit them to the tax authority (BR-PAY-059 P2), together
     * with {@link #PIT_VIEW}; separate from issuing ({@link #PIT_DECLARATION}, decision PAY-P2-23). The issuer signing
     * its own certificate is a segregation-of-duties WARN by default (Core SoD rule can make it BLOCK).
     */
    public static final String PIT_SIGN = "pay.pit_sign.execute";

    // Dev4 pay-p2 ------------------------------------------------------------------------------------------------

    /** See the People events applied to payroll and what they became (BR-PAY-086 P2, BR-PAY-094): amounts, P2. */
    public static final String PEOPLE_EVENT_VIEW = "pay.peopleevent.view";

    /** Retry or ignore a People event that could not be applied (no open period, component to fix). */
    public static final String PEOPLE_EVENT_UPDATE = "pay.peopleevent.update";

    /** See salary advance requests (BR-PAY-090). */
    public static final String ADVANCE_VIEW = "pay.advance.view";

    /** Request, cancel and mark paid salary advances for employees (BR-PAY-090); approval is the loan workflow. */
    public static final String ADVANCE_UPDATE = "pay.advance.update";

    /** Employee self-service: request one's own salary advance and follow it (BR-PAY-090), with SELF scope. */
    public static final String ADVANCE_SELF = "pay.advance.self";

    /** See how employees are paid (transfer / cash / mixed, BR-PAY-111) and the cash pay lists of runs. */
    public static final String PAYMENT_METHOD_VIEW = "pay.paymentmethod.view";

    /** Set the payment method of employees and mark cash payments paid (BR-PAY-111). */
    public static final String PAYMENT_METHOD_UPDATE = "pay.paymentmethod.update";

    /** Finance approval of a generated bank payment file before it is sent (BR-PAY-112); never its generator. */
    public static final String BANKFILE_APPROVE = "pay.bankfile.approve";

    /** Import the bank's payment result file and see the reconciliation of a bank payment file (BR-PAY-112). */
    public static final String BANKFILE_STATUS = "pay.bankfile.status";
}
