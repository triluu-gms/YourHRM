# Payroll golden pack

This folder holds the golden scenarios of the payroll kernel (US-PAY-115..119, NFR-PAY-008). Each scenario gives the
inputs of a payroll case, the expected amounts computed **by hand from the law and the legal parameters**, and the
derivation. The pack runs in CI on every build (`GoldenPackTest`). Before a legal pack is published it also runs
against the draft pack (US-PAY-120). It ships in the application jar for that reason, not only in the tests.

Every scenario has `consultant_signoff: pending` until a Vietnamese payroll consultant has checked it (NFR-PAY-008).
Nobody but the consultant changes it to `validated`. All legal values are examples (`[verify-legal]`), not confirmed
law.

## Files

| File | Content |
|---|---|
| `pack.yaml` | Manifest: pack `version` (bump it on every change), `kernel` line, `defaultLegalPack`, `legalPacks`, `files` |
| `legal/*.yaml` | Legal parameter values the expected amounts assume (`values`, plus dated `changes`) |
| `framework/` | Smoke scenarios of the framework itself |
| `earnings/` | US-PAY-116: GROSS, proration, segments, OT, minimum wage, allowances |
| `insurance/` | US-PAY-117: SI/HI/UI/TNLĐ-BNN, caps, 14-day rule, eligibility, foreigners, multi-contract, KPCĐ and union dues |
| `pit/` | US-PAY-118: resident, non-resident, casual, month-cumulative, concurrent employments, NET gross-up, brackets |
| `special/` | US-PAY-119: loans and deductions, final pay, annual PIT finalisation, retro and severance |

## Scenario file

```yaml
area: EARNINGS                     # report grouping
defaults:                          # merged into every scenario, section by section
  consultant_signoff: pending
  legalPack: brd-2025
  input:
    period: {start: 2027-01-01, end: 2027-01-31, stdDays: 21, stdHours: 168}
scenarios:
  - id: ERN-001                    # unique in the pack
    title: one line
    target: KERNEL                 # KERNEL (default) | CASUAL | ANNUAL_PIT | RETRO | SEVERANCE
    status: active                 # active (default) | pending | disputed
    consultant_signoff: pending    # pending | validated | rejected
    since: "1.0"                   # first kernel version (default 1.0)
    until: "2.0"                   # optional: kernel version from which it no longer applies
    legal: {PIT.CASUAL.THRESHOLD: 5000000}   # optional: values on top of the legal pack
    refs: [BR-PAY-022, "[verify-legal] ..."]
    tags: [GROSS, PRORATION]
    note: why pending or disputed  # required unless active
    derivation: |                  # required: the hand calculation
      20,000,000 x 15 / 21 = 14,285,714.29 -> 14,285,714
    input: {...}
    expect: {...}
```

- **active** scenarios run and must match to the dong.
- **pending** scenarios do not run. They cover features the kernel does not have yet. Their expected values are
  still written, and the report lists them.
- **disputed** scenarios run but never fail the build. The law or the BRD is ambiguous; the `note` says why. The report
  lists them with their differences.

### `input` of a KERNEL scenario (one employment, one pay period)

| Section | Fields (default) |
|---|---|
| `period` | `start`, `end`, `stdDays`, `stdHours`, `workingDays` (`MON_FRI` / `MON_SAT` / `ALL`), `holidays: [date]`, `legalChanges: [date]` |
| `employee` | `hireDate` (2020-01-01), `endDate`, `residency` (RESIDENT), `pitMethod`, `dependants` (0), `family` (true), `insured` ([SI, HI, UI, OA_OD]), `region` (I), `unionMember` (false), `kpcd` (false), `oaOdRatePct` |
| `salaries` | list of `{from (2020-01-01), to (exclusive), basis (GROSS), kind (MONTHLY), base, agreedNet, siSalary, probationPct, allowances: [{code, amount, inSi}]}` |
| `attendance` | list of `{category, qty, from, to, afterDayOt}`; no list = no timesheet (worked = standard days) |
| `inputs` | variable inputs `{code, amount, date}` |
| `components` | `{code, type (ALLOWANCE), method, amount, formula, inStructure, contractAllowance, calcOrder, pit: {treatment, capKey, capAmount, capPeriod}, bases: [si, leavePay, otRate, ...], proration: {prorated, basis, rule, thresholdDays}, grossNet: {scope, netGuaranteed}, rounding: {mode, unit}}` |
| `pit` | `{taxMonth, shortContract, commitment, employments, familyClaims, prior: {taxable, insurance, otherDeductions, withheld, runs}}` |
| `deductions` | `{ref, orderType (LOAN), source, code, name, priority, amount, pct, carried, capPct, remaining, settleOnExit}` |
| `settings` | `{otMultiplierPct: {OT-WD: 150}, deductionOrder: [...], netPayRounding: {mode, unit}}` |

`CASUAL`: `{paymentDate, gross, nonResident, commitment}`. `ANNUAL_PIT`: `{taxYear, selfMonths, dependantMonths,
employedFrom, employedTo, months: [{month, source, taxable, insurance, otherDeductions, withheld}]}`.

### `expect`

Only the values listed are checked. Amounts are compared by value, to the dong.

| Key | Meaning |
|---|---|
| `lines: {CODE: amount, CODE/DETAIL: amount}` | sum of the rounded line amounts with that code (and detail, e.g. `OT_PAY/OT-WD`) |
| `taxable`, `exempt`, `quantity` | the same sum over the PIT-taxable part, exempt part or quantity |
| `absent: [CODE]` | no such line |
| `totals` | `gross`, `employeeInsurance`, `employerInsurance`, `taxableIncome`, `familyDeduction`, `assessable`, `pit`, `deductions`, `net` |
| `contributions: {SI: {...}}` | per type SI/HI/UI/OA_OD/TU: `status`, `reason`, `basis`, `cap`, `eeRatePct`, `erRatePct`, `employee`, `employer` |
| `pit` | `method`, `basis`, `residency`, `familyApplied`, `taxable`, `exempt`, `insurance`, `selfDeduction`, `dependants`, `dependantDeduction`, `otherDeductions`, `assessable`, `monthTotal`, `alreadyWithheld`, `amount`, `borneByEmployer`, `taxMonth` |
| `grossUp` | `base`, `target`, `employerPit` |
| `recoveries: {ref: {...}}` | `due`, `recovered`, `carried`, `reason` |
| `exceptions: [code]`, `noException: [code]`, `noExceptions: true` | run exceptions that must / must not be raised |
| `segments` | number of segments |
| `error` | the calculation must fail with this error code |

`RETRO` (one origin period, US-PAY-086, decision P14-03): the kernel input of the scenario with `originPeriod`
(merged over `period`) is calculated twice — as paid (`paidWith`, `dependantsBefore`) and as known now (`knownNow`,
`dependantsNow`, origin `attendance` plus `attendanceDelta: {CATEGORY: signed qty}`), both with the origin period's
legal values — and compared per component by the same pure function as the paying run (`RetroDeltas`).
`paidWith` / `knownNow` are a monthly GROSS base or `{salaries: [...]}`; `salary` is the base of both. With
`paymentPeriod` (merged over `period`) the paying period is calculated with the `RETRO:yyyy-MM` adjustments.
`SEVERANCE` (US-PAY-088, decision P14-05; same pure function as `SeveranceService`): `kind` (SEVERANCE / JOB_LOSS),
`endDate` (default `period.end`), the service as `serviceFrom` (+ `bhtnFrom`: UI months to subtract) or
`serviceMonthsNotCovered`, the 6-month average `average6m`; or only `statutory` (an amount already computed) and
`paid` (what is paid, default the statutory amount).

CASUAL expects `method`, `pit`, `net`. ANNUAL_PIT expects `taxable`, `insurance`, `otherDeductions`, `selfDeduction`,
`dependantDeduction`, `assessable`, `due`, `withheld`, `refund`, `payable`, `missingMonths`.
RETRO expects `retroLines: {CODE: delta}` (the paying period's `RETRO:` lines with `paymentPeriod`, else the deltas),
`siDelta` (sum of the contribution deltas), `pitDelta` (PIT the retro pays for the origin month), `siAdjustmentMonth`
(origin month the recalculated contributions are restated for), `pitMonth` (tax month of the paying period) and
`exceptions` (the exact set of exceptions of the recalculation; `[]` = none). SEVERANCE expects `serviceYears`,
`months` (months of salary paid, minimum included), `basis`, `amount` (statutory), `pitExempt`, `taxable`.

## How a scenario runs

1. It is skipped when the current kernel version is outside `[since, until)`, or when it is pending.
2. The input is built with the legal pack the expected values assume (or a draft pack, see below). Then it is
   calculated.
3. Each expected value is compared. A difference is reported as `expected / got / delta`.
4. **Determinism** (NFR-PAY-002/003): the result hash of the plain run, the run that records its reads, and the replay
   from the sealed input snapshot in its stored (canonical JSON) form must be identical. The CI test also runs the
   whole pack twice and compares every hash.

## Against a draft legal pack (US-PAY-120)

The calculation reads the draft values. A scenario that reads a value different from the one its expected amounts
assume is **AFFECTED**: its differences are information for the reviewer, and its expected values need updating and
consultant sign-off. A scenario that reads only unchanged values must still pass, otherwise the draft breaks the
kernel. A draft that leaves out a value the kernel needs fails the scenario with `legal-parameter-missing`.

Numbers and dates are read as text and parsed exactly, never through floating point. Only `true`/`false` are booleans.
