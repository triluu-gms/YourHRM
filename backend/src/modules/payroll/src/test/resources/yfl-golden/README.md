# YFL golden scenarios

Every `*.yaml` file in this folder runs as part of the payroll unit tests (`YflGoldenTest`). These scenarios are how
BR-PAY-005 is proven function by function. They're also the SP-4 harness (US-PAY-008): to check that a pilot rule can
be written in YFL, add a file here. No Java is needed.

All amounts and rates in these files are **examples**, not confirmed law (`[verify-legal]`).

## Format

```yaml
name: Short title
context:                       # what the formula can read; every section is optional
  elements:   {BASIC: 10000000}            # values of other pay components (ELEMENT / bare code)
  components: [ALLOW_PHONE]                # codes that exist but have no value here (read as 0)
  params:     {pit.meal_cap: 730000, flag: true}   # legal parameters (PARAM)
  paramTypes: {missing.key: DECIMAL}       # known to the pack, but no value on the date
  attendance: {WORKED_DAYS: 22}            # Attendance Result quantities (ATT)
  attendanceCategories: [UNPAID_DAYS]      # categories that exist but have no line (read as 0)
  inputs:     {BONUS_KPI: 2000000}         # variable inputs per component code (INPUT)
  employee:   {hire_date: 2020-06-15, worker_category: EMPLOYEE}   # EMP attributes
  ytd:        {UNIFORM_EXEMPT_YTD: 4000000}
  tables:                                  # keyed lookup tables and pay scales (LOOKUP)
    SCALE_OFFICE:
      keyTypes: [TEXT, TEXT]
      valueType: DECIMAL
      rows: [{keys: [G3, S1], value: 8000000}]
  bands:                                   # band tables (BRACKET)
    PIT_EXAMPLE: [{from: 0, to: 10000000, rate: 0.05}, {from: 10000000, rate: 0.10}]
  period: {start: 2027-01-01, end: 2027-01-31, segmentStart: 2027-01-10, segmentEnd: 2027-01-31,
           stdDays: 26, stdHours: 208}
  prorationFactor: 0.5                     # what PRORATE multiplies by in this scenario
cases:
  - name: optional label
    formula: ROUND(BASIC / STD_DAYS() * ATT("WORKED_DAYS"), 0, "HALF_UP")
    type: DECIMAL                          # optional: the result type the formula must have
    expect: 8461538                        # exact; numbers are compared by value
    dependencies: [ATT:WORKED_DAYS, ELEMENT:BASIC]   # optional: sorted KIND:CODE list
  - formula: LOOKUP("SCALE_OFFICE", "G3", "S9")
    expectError: LOOKUP_KEY_MISSING        # a calculation error code
  - formula: BONUS_X
    expectCompileError: YFL-REF-002        # a save-time error code
  - formula: EMP("pay_basis")
    context: {employee: {pay_basis: ~}}    # per-case override, merged section by section
    expectError: ATTRIBUTE_MISSING
```

Numbers and dates are read as text and parsed exactly, never through floating point. Only `true` and `false` are
booleans; `yes`, `no`, `on` and `off` stay text.
