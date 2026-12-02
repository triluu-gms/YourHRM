/**
 * Payroll module (BRD 04-payroll, schema {@code pay}): the pay component catalogue (BR-PAY-001) and, in later
 * stories, the formula engine, pay groups and calendars, payroll runs, SI / PIT, payslips, bank files and GL export.
 * Connects with its own pool and login role {@code yhrm_app_pay} (ADR-0021). Only {@code vn.yourhrm.payroll.api} is
 * visible to other modules.
 */
@ApplicationModule(displayName = "Payroll")
package vn.yourhrm.payroll;

import org.springframework.modulith.ApplicationModule;
