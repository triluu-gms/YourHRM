package vn.yourhrm.people.api;

/**
 * Permission codes owned by People (registered through People's {@code PermissionCatalogue}; owner module {@code hr},
 * so every code starts with {@code hr.}). Data scope (legal entity, org unit, location, SELF, reports) comes from the
 * role grant and is applied per employment with {@code AuthorizationTarget.Employee}.
 */
public final class PeoplePermissions {

    private PeoplePermissions() {
    }

    /** Employee list, profile, employment, assignment and contract summaries (US-PPL-015/016). P3 values masked. */
    public static final String EMPLOYEE_VIEW = "hr.employee.view";
    /** Employee list export through the SaaS list export, masked unless the exporter may unmask (BR-PPL-152). */
    public static final String EMPLOYEE_EXPORT = "hr.employee.export";

    /** Person master data: identity, documents, addresses, contacts, qualification, SI / tax profile (EP-PPL-01). */
    public static final String PERSON_CREATE = "hr.person.create";
    public static final String PERSON_UPDATE = "hr.person.update";
    /** Unmask P3 values (national id, tax code, SI no., bank account, ethnicity, religion, health); every use audited. */
    public static final String PERSON_VIEW_SENSITIVE = "hr.person.view_sensitive";
    /** Merge two duplicate persons (US-PPL-004); privileged. */
    public static final String PERSON_MERGE = "hr.person.merge";

    /** Hire (direct and concurrent), cancel a pre-hire, employment data, primary employment, insurance participation. */
    public static final String EMPLOYMENT_CREATE = "hr.employment.create";
    public static final String EMPLOYMENT_UPDATE = "hr.employment.update";

    /** Job changes, temporary transfers, corrections of assignment history (EP-PPL-04). */
    public static final String ASSIGNMENT_UPDATE = "hr.assignment.update";

    /** BR-PPL-044 {@code compensation}: view / propose agreed pay. Every view and change is audited. */
    public static final String COMPENSATION_VIEW = "hr.compensation.view";
    public static final String COMPENSATION_UPDATE = "hr.compensation.update";

    /** Labour contracts, appendices, suspensions, probation results (EP-PPL-06). */
    public static final String CONTRACT_VIEW = "hr.contract.view";
    public static final String CONTRACT_CREATE = "hr.contract.create";
    public static final String CONTRACT_UPDATE = "hr.contract.update";

    /** HR decisions (BR-PPL-130). */
    public static final String DECISION_VIEW = "hr.decision.view";
    public static final String DECISION_CREATE = "hr.decision.create";
    public static final String DECISION_UPDATE = "hr.decision.update";

    /** Family members and PIT dependants (EP-PPL-03). */
    public static final String DEPENDANT_VIEW = "hr.dependant.view";
    public static final String DEPENDANT_UPDATE = "hr.dependant.update";

    /** Salary bank accounts (BR-PPL-015); changes need approval, ESS changes need step-up. */
    public static final String BANK_ACCOUNT_VIEW = "hr.bank_account.view";
    public static final String BANK_ACCOUNT_UPDATE = "hr.bank_account.update";

    /** Tax residency and VN presence periods (BR-PPL-023), incl. review of Payroll's 183-day proposals. */
    public static final String TAX_RESIDENCY_UPDATE = "hr.tax_residency.update";

    /** Special statuses (BR-PPL-021); health-related types are sensitive. */
    public static final String SPECIAL_STATUS_VIEW = "hr.special_status.view";
    public static final String SPECIAL_STATUS_UPDATE = "hr.special_status.update";

    /** Work permits of foreign workers (BR-PPL-020). */
    public static final String WORK_PERMIT_UPDATE = "hr.work_permit.update";

    /** Separation: request, approve via workflow, protected-employee override (EP-PPL-08). */
    public static final String SEPARATION_VIEW = "hr.separation.view";
    public static final String SEPARATION_CREATE = "hr.separation.create";
    public static final String SEPARATION_UPDATE = "hr.separation.update";

    /** Labour book, 6-monthly report, monthly fluctuation notice and their submission log (EP-PPL-09). */
    public static final String STATUTORY_REPORT_VIEW = "hr.statutory_report.view";
    public static final String STATUTORY_REPORT_EXECUTE = "hr.statutory_report.execute";

    /** Opening-balance employee import types (EP-PPL-13). */
    public static final String IMPORT_RUN = "hr.import.run";

    /** DSR export / anonymisation handlers of People data (BR-PPL-153); privileged. */
    public static final String DSR_EXECUTE = "hr.dsr.execute";

    /**
     * Employee self-service (EP-PPL-10), granted with scope SELF: my profile, my employment and documents, and my
     * requests (dependant, bank account with step-up, resignation).
     */
    public static final String ESS_VIEW = "hr.ess.view";
    public static final String ESS_REQUEST = "hr.ess.request";

    // Dev2 ppl-p2 -------------------------------------------------------------------------------------------------
    /** Employee document repository (BR-PPL-133): view and manage filed documents in scope. */
    public static final String EMPLOYEE_DOCUMENT_VIEW = "hr.employee_document.view";
    public static final String EMPLOYEE_DOCUMENT_MANAGE = "hr.employee_document.manage";
    /** Document categories with retention and confidentiality (BR-PPL-133, NFR-PPL-012); tenant-wide. */
    public static final String DOCUMENT_CATEGORY_MANAGE = "hr.document_category.manage";
    /** Place / release a legal hold (NFR-PPL-012, BR-PPL-154); privileged, audited. */
    public static final String LEGAL_HOLD_MANAGE = "hr.legal_hold.manage";
    /** Retention purge review and run (BR-PPL-154); privileged. */
    public static final String RETENTION_EXECUTE = "hr.retention.execute";
    /** HR letters on request (BR-PPL-132): view the requests, issue / reject them. */
    public static final String LETTER_VIEW = "hr.letter.view";
    public static final String LETTER_ISSUE = "hr.letter.issue";
    /** Send contracts / decisions / letters for e-signature and follow their envelopes (BR-PPL-058/134). */
    public static final String ESIGN_SEND = "hr.esign.send";
    // Dev3 ppl-p2 ---------------------------------------------------------------------------------------------------

    /** Checklist templates per event, legal entity and employee category (BR-PPL-060). */
    public static final String CHECKLIST_TEMPLATE_VIEW = "hr.checklist_template.view";
    public static final String CHECKLIST_TEMPLATE_UPDATE = "hr.checklist_template.update";

    /** On/offboarding and transfer checklists of employees, dashboard (BR-PPL-060/063); scope = the employees. */
    public static final String CHECKLIST_VIEW = "hr.checklist.view";
    public static final String CHECKLIST_UPDATE = "hr.checklist.update";

    /**
     * Completing the checklist tasks assigned to me, my role (IT, Finance, Admin ...) or, as line manager, to the
     * manager of the employee (BR-PPL-060/062). Employees complete their own tasks with {@link #ESS_REQUEST}.
     */
    public static final String CHECKLIST_TASK_UPDATE = "hr.checklist_task.update";

    /** Pre-hire portal invitations and verification of what the new hire submitted (BR-PPL-061). */
    public static final String PREBOARDING_VIEW = "hr.preboarding.view";
    public static final String PREBOARDING_MANAGE = "hr.preboarding.manage";

    /** Offboarding hand-over: assets, hand-over minutes, department clearances (BR-PPL-062). */
    public static final String OFFBOARDING_VIEW = "hr.offboarding.view";
    public static final String OFFBOARDING_UPDATE = "hr.offboarding.update";

    /** Answers of exit interviews (BR-PPL-062); sensitive, audited. */
    public static final String EXIT_INTERVIEW_VIEW = "hr.exit_interview.view";

    /** Post-separation obligations, rehire eligibility (BR-PPL-076). */
    public static final String POST_SEPARATION_VIEW = "hr.post_separation.view";
    public static final String POST_SEPARATION_UPDATE = "hr.post_separation.update";

    /** Discipline cases, work suspensions and expungement (BR-PPL-080..084); sensitive, every view audited. */
    public static final String DISCIPLINE_VIEW = "hr.discipline.view";
    public static final String DISCIPLINE_UPDATE = "hr.discipline.update";

    /** Material liability (bồi thường thiệt hại) and its instalment plan (BR-PPL-083); amounts are P2. */
    public static final String LIABILITY_VIEW = "hr.liability.view";
    public static final String LIABILITY_UPDATE = "hr.liability.update";

    /** Rewards (khen thưởng) and their hand-off to Payroll (BR-PPL-085); amounts are P2. */
    public static final String REWARD_VIEW = "hr.reward.view";
    public static final String REWARD_UPDATE = "hr.reward.update";

    // end Dev3 ppl-p2 -----------------------------------------------------------------------------------------------
    // Dev4 ppl-p2: performance appraisal, training, expenses and cash advances (BR-PPL-090..094, 100..102, 110..113)

    /** Appraisal results of employees in scope (BR-PPL-090..094). Scores and ratings are P2. */
    public static final String APPRAISAL_VIEW = "hr.appraisal.view";
    /** HR: templates, cycles (launch, phases, finalise), KPI library, probation appraisals. */
    public static final String APPRAISAL_UPDATE = "hr.appraisal.update";
    /** Line manager: goals and the manager review of the appraisals in scope (usually DIRECT_REPORTS). */
    public static final String APPRAISAL_REVIEW = "hr.appraisal.review";
    /** Calibration sessions and calibrated ratings (BR-PPL-092). */
    public static final String APPRAISAL_CALIBRATE = "hr.appraisal.calibrate";

    /** Course catalogue, classes, enrolments, attendance and results; mandatory training compliance (BR-PPL-100/102). */
    public static final String TRAINING_VIEW = "hr.training.view";
    public static final String TRAINING_UPDATE = "hr.training.update";
    /** Training commitments / contracts and their refund on early leave (BR-PPL-101, Labour Code Art. 62). */
    public static final String TRAINING_BOND_UPDATE = "hr.training_bond.update";

    /** Expense claims and cash advances of employees in scope (BR-PPL-110..113). */
    public static final String EXPENSE_VIEW = "hr.expense.view";
    /** Finance: record advance payouts, settle advances, request deductions, export reimbursements. */
    public static final String EXPENSE_UPDATE = "hr.expense.update";
    /** Expense types, policy limits and reimbursement routes (BR-PPL-110/112). */
    public static final String EXPENSE_CONFIG = "hr.expense.config";
    /** Finance export file of reimbursements routed to accounting (BR-PPL-112). */
    public static final String EXPENSE_EXPORT = "hr.expense.export";
    // end Dev4 ppl-p2
    // Dev1 ppl-p2 -------------------------------------------------------------------------------------------------
    /** Who holds which position, vacancy / over-budget against Core's FTE budget (BR-PPL-038). */
    public static final String POSITION_INCUMBENCY_VIEW = "hr.position_incumbency.view";
    /** Mass changes (BR-PPL-036): prepare, submit for approval, run, re-run failed rows; reorg mapping fixes (039). */
    public static final String MASS_CHANGE_MANAGE = "hr.mass_change.manage";
    /** The employee timeline (BR-PPL-006); salary entries additionally need {@link #COMPENSATION_VIEW}. */
    public static final String TIMELINE_VIEW = "hr.timeline.view";
    /** Step-increase schedule and due list (BR-PPL-042). */
    public static final String GRADE_PROGRESSION_VIEW = "hr.grade_progression.view";
    /** Step-increase rules and postponements (BR-PPL-042). */
    public static final String GRADE_PROGRESSION_MANAGE = "hr.grade_progression.manage";
    /** MSS (BR-PPL-121): my team and its org chart; granted to line managers (role MANAGER). */
    public static final String MSS_TEAM_VIEW = "hr.mss.team.view";
    /** MSS (BR-PPL-121): initiate a transfer / promotion for a report (goes through approval). */
    public static final String MSS_CHANGE_INITIATE = "hr.mss.change.initiate";
    /** MSS (BR-PPL-122): delegate my approvals while I am away (Core delegation, BR-CORE-055). */
    public static final String MSS_DELEGATION_MANAGE = "hr.mss.delegation.manage";
    // end Dev1 ppl-p2
}
