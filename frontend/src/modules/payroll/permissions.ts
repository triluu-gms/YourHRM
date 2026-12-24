/** Payroll permission codes (backend `vn.yourhrm.payroll.api.PayrollPermissions`); menus, guards and gates use these only. */
export const PayrollPermissions = {
  /** Pay component catalogue, versions, PIT split preview, legal values (BR-PAY-001/002). */
  COMPONENT_VIEW: 'pay.component.view',
  COMPONENT_UPDATE: 'pay.component.update',
  /** YFL formulas and lookup tables (BR-PAY-003, ADR-0008). */
  FORMULA_VIEW: 'pay.formula.view',
  FORMULA_UPDATE: 'pay.formula.update',
  /** Pay groups, pay calendars, assignment rules (BR-PAY-008/009/085). */
  PAYGROUP_VIEW: 'pay.paygroup.view',
  PAYGROUP_UPDATE: 'pay.paygroup.update',
  /** Assign an employment to a pay group, by hand or by the rules. */
  PAYGROUP_ASSIGN: 'pay.paygroup.assign',
  /** Manage who may see a confidential pay group. */
  PAYGROUP_CONFIDENTIAL: 'pay.paygroup.confidential',
  /** Publish a pay calendar (opens the T&A periods). */
  CALENDAR_PUBLISH: 'pay.calendar.publish',
  /** Pay scales, grade bands, salary structures. */
  COMPENSATION_VIEW: 'pay.compensation.view',
  COMPENSATION_UPDATE: 'pay.compensation.update',
  SIMULATION_RUN: 'pay.simulation.run',
  SI_VIEW: 'pay.si.view',
  SI_UPDATE: 'pay.si.update',
  SI_DECLARATION: 'pay.si.declaration',
  PIT_VIEW: 'pay.pit.view',
  PIT_UPDATE: 'pay.pit.update',
  PIT_SELF: 'pay.pit.self',
  PIT_SUBMIT_SELF: 'pay.pit_submit.self',
  /** Prepare the PIT returns; issue, cancel and replace certificates (signing them is `PIT_SIGN`, PAY-P2-23). */
  PIT_DECLARATION: 'pay.pit.declaration',
  INPUT_VIEW: 'pay.input.view',
  INPUT_UPDATE: 'pay.input.update',
  BANKFILE_VIEW: 'pay.bankfile.view',
  BANKFILE_UPDATE: 'pay.bankfile.update',
  BANKFILE_GENERATE: 'pay.bankfile.generate',
  GL_VIEW: 'pay.gl.view',
  GL_UPDATE: 'pay.gl.update',
  GL_EXPORT: 'pay.gl.export',
  REMINDER_RUN: 'pay.reminder.run',
  RETENTION_VIEW: 'pay.retention.view',
  RETENTION_ARCHIVE: 'pay.retention.archive',
  /** Reports of the payroll nightly job (BR-PAY-084, BR-PAY-123); tenant-wide scope only. */
  JOB_VIEW: 'pay.job.view',
  /** Run the payroll nightly job now; tenant-wide scope only. */
  JOB_RUN: 'pay.job.run',
  LOAN_VIEW: 'pay.loan.view',
  LOAN_UPDATE: 'pay.loan.update',
  LOAN_SELF: 'pay.loan.self',
  DEDUCTION_VIEW: 'pay.deduction.view',
  DEDUCTION_UPDATE: 'pay.deduction.update',
  OPENING_LOAD: 'pay.opening.load',
  OPENING_SIGNOFF: 'pay.opening.signoff',
  GOLDEN_VERIFY: 'pay.golden.verify',
  GOLDEN_SIGNOFF: 'pay.golden.signoff',
  RUN_VIEW: 'pay.run.view',
  RUN_UPDATE: 'pay.run.update',
  RUN_SUBMIT: 'pay.run.submit',
  RUN_UNLOCK: 'pay.run.unlock',
  RUN_PAY: 'pay.run.pay',
  PAYSLIP_VIEW: 'pay.payslip.view',
  PAYSLIP_SEND: 'pay.payslip.send',
  PAYSLIP_SELF: 'pay.payslip.self',
  PAYSLIP_PRINT: 'pay.payslip.print',
  SETTLEMENT_VIEW: 'pay.settlement.view',
  SETTLEMENT_UPDATE: 'pay.settlement.update',
  // Dev2 pay-p2
  RUN_REVERSE: 'pay.run.reverse',
  CLOSE_RULE_VIEW: 'pay.close_rule.view',
  CLOSE_RULE_UPDATE: 'pay.close_rule.update',
  BONUS_RULE_VIEW: 'pay.bonus_rule.view',
  BONUS_RULE_UPDATE: 'pay.bonus_rule.update',
  // end Dev2 pay-p2
  // Dev1 pay-p2 (BR-PAY-006/011/013/029/114/124)
  /** Try a formula on one employee and pay period (BR-PAY-006). */
  FORMULA_TRIAL: 'pay.formula.trial',
  /** Apply the Vietnamese starter template (BR-PAY-011). */
  TEMPLATE_APPLY: 'pay.template.apply',
  /** Exchange-rate policies of foreign-currency salaries and the rates runs used (BR-PAY-013). */
  FX_VIEW: 'pay.fx.view',
  FX_UPDATE: 'pay.fx.update',
  /** Pay cost estimate gross ↔ net and employer cost (BR-PAY-124). */
  ESTIMATE_RUN: 'pay.estimate.run',
  /** Push variable inputs through the API (BR-PAY-029, API clients). */
  INPUT_API: 'pay.input.api',
  /** Cost allocation rules, project hours and run allocation (BR-PAY-114). */
  COSTALLOC_VIEW: 'pay.costalloc.view',
  COSTALLOC_UPDATE: 'pay.costalloc.update',
  // Dev3 pay-p2: statutory SI / PIT (BR-PAY-048, 049, 059 P2, 063, 064)
  /** Retroactive SI adjustments with late-payment interest (BR-PAY-048). */
  SI_RETRO: 'pay.si_retro.manage',
  /** SI liabilities of a legal entity (BR-PAY-049). */
  SI_DEBT_VIEW: 'pay.si_debt.view',
  /** SI payments and employee SI arrears (BR-PAY-049). */
  SI_DEBT_UPDATE: 'pay.si_debt.update',
  /** Prior-employer income for the PIT finalisation (BR-PAY-063). */
  PIT_PRIOR_INCOME: 'pay.pit_prior.update',
  /** How retro pay is taxed per legal entity (BR-PAY-064). */
  PIT_RETRO: 'pay.pit_retro.configure',
  /**
   * Sign and transmit PIT withholding certificates (BR-PAY-059 P2), with `PIT_VIEW`. Separate from issuing them
   * (`PIT_DECLARATION`, PAY-P2-23); the issuer signing its own certificate is a SoD warning (or blocked by a tenant rule).
   */
  PIT_SIGN: 'pay.pit_sign.execute',
  // Dev4 pay-p2
  PEOPLE_EVENT_VIEW: 'pay.peopleevent.view',
  PEOPLE_EVENT_UPDATE: 'pay.peopleevent.update',
  /** Salary advance requests (BR-PAY-090). */
  ADVANCE_VIEW: 'pay.advance.view',
  ADVANCE_UPDATE: 'pay.advance.update',
  ADVANCE_SELF: 'pay.advance.self',
  /** Payment methods (transfer / cash / mixed) and cash pay lists (BR-PAY-111). */
  PAYMENT_METHOD_VIEW: 'pay.paymentmethod.view',
  PAYMENT_METHOD_UPDATE: 'pay.paymentmethod.update',
  /** Finance approval of a bank payment file; bank status import and reconciliation (BR-PAY-112). */
  BANKFILE_APPROVE: 'pay.bankfile.approve',
  BANKFILE_STATUS: 'pay.bankfile.status',
} as const;
