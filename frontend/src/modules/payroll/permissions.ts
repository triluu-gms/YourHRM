/** Payroll permission codes (backend `vn.yourhrm.payroll.api.PayrollPermissions`); menus, guards and gates use these only. */
export const PayrollPermissions = {
  /** Reports of the payroll nightly job (BR-PAY-084, BR-PAY-123); tenant-wide scope only. */
  JOB_VIEW: 'pay.job.view',
  /** Run the payroll nightly job now; tenant-wide scope only. */
  JOB_RUN: 'pay.job.run',
} as const;
