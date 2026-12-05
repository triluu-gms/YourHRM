# Sample data (local development only)

Creates a realistic data set through the backend REST API, so every frontend screen built so far has data to show.
Records go through the real services, approval workflows, audit and events. The data set has 3 legal entities,
15 org units, 18 employees (plus one concurrent employment), contracts in every state, decisions, family members and
PIT dependants, bank accounts, separations, statutory reports and open approval tasks.

## Run

```powershell
./scripts/dev-reset.ps1 -Force            # DELETES local Docker volumes; reloads DDL, realm, dev tenant, reference data
# (re)start the backend with the dev profile:
cd backend; $env:SPRING_PROFILES_ACTIVE='dev'; ./gradlew.bat :app:bootRun
node scripts/sample-data/seed.mjs         # ~3 min; prints ✓ / ✗ per step
```

`node scripts/sample-data/seed.mjs core` seeds Core only, `... people` Core + People, `... attendance` Core + Payroll's
pay groups + Time & Attendance (People must exist), `... payroll` Core + Payroll (People and T&A must exist). The full
run goes Core → People → Payroll setup → T&A → Payroll processing, because T&A builds its attendance periods from
Payroll's pay calendars and assignments. The Core part can be re-run safely, because it looks up records by code. The People
part creates new records, so for a second clean set run `dev-reset.ps1` again. It starts by creating Payroll's contract
allowances (`ALW_LUNCH`, `ALW_PHONE` ...) from the PIT presets, because People accepts only the allowance codes Payroll
defines. The attendance part skips what it finds (by code, by date or by file hash), but it needs a database whose
People data was created while the T&A module was running: T&A learns about employees only from People's in-process
events, and no resync endpoint exists.

## Logins (Keycloak realm `yourhrm`; frontend http://localhost:5173)

| Login | Password | Who | Use it to test |
|---|---|---|---|
| `admin` | `admin_dev` | Tenant owner (all permissions) | All admin screens; submitted most requests |
| `hr.admin` | `Hr@12345` | HR Admin (system role), employee Phạm Thị Thu | Approval inbox: hire, salary, temporary transfer, primary employment, dependants |
| `hr.viewer` | `Hr@12345` | Custom role HR_VIEWER (view only, PII masked, HQ only) | Permission gates, masking, data scope |
| `manager.it` | `Mgr@12345` | Line manager of the Technology division (Trần Văn Hùng) | Line-manager inbox (bank account step 1), team views |
| `manager.sales` | `Mgr@12345` | Line manager of Sales (Lê Thị Mai) | Resignation approval (step 1) |
| `employee` | `employee_dev` | ESS: Nguyễn Văn An | Self-service profile, family, dependants, bank account |
| `employee2` | `Emp@12345` | ESS: Hoàng Thị Bình | Self-service resignation (pending) |

## What each screen should show

* **Employer / structure**
  * 3 legal entities: HQ, MFG and SGN. Their address versions start on 2025-07-01, so the min-wage regions are I/II.
  * 6 locations, one of them a remote warehouse in region III.
  * Org tree with divisions and teams; cost centres; 6 employee categories.
  * Job families, grades G1–G6 and 11 job titles, including a hazardous one (Welder, category IV).
* **Access**
  * System roles HR_ADMIN, ESS, LINE_MANAGER …, plus the custom roles HR_VIEWER, PAYROLL_PREP and ESS_HR.
  * 7 users with role assignments.
* **Workflow**
  * Definition BANK_2STEP: line manager, then HR.
  * Open tasks for hr.admin, manager.it and manager.sales.
* **Employees**: 18 hires dated 2025-07 to 2026-11; Quang Minh's hire is still PENDING.
* **Contracts**
  * Probation ending within 30 days: Đỗ Minh Quân.
  * Definite contracts expiring within 60 days: Bình, Kiên and John Smith.
  * Long's contract was renewed; Lan's contract is suspended.
  * Nga passed probation and moved to a definite contract.
  * An has a signed appendix.
  * Kiên has a contract-expiry separation in DRAFT.
  * **Generate** renders the bilingual VN/EN labour contract (template `HR_LABOUR_CONTRACT`); **Open** shows the
    signed scan that was uploaded when the contract was signed.
* **Changes**
  * An was promoted on 2026-07-01, with his salary set by the signed appendix.
  * Đức was transferred to QA; Tùng's cost centre changed and he got a salary increase.
  * Long's temporary transfer is pending; Hùng's salary review is pending.
  * Hải's decision was signed, then reissued.
* **Compliance**
  * John Smith is a foreign worker:
    * passport (with scan) and a work visa expiring within 45 days;
    * work permit expiring together with his contract;
    * tax residency NON_RESIDENT;
    * a residency proposal from Payroll, inserted with SQL because it arrives by integration and no API creates it.
  * Thu's passport expires within 40 days.
  * Hạnh is pregnant (a protected employee); Tùng is a union member.
* **Family / PIT**: approved dependants for Hạnh (child) and An (father). Pending: Tùng's second child, and An's child submitted through ESS.
* **Bank accounts**: every employee has one, approved through the two steps. An's is pending with manager.it.
* **Separations**
  * Đức: MUTUAL_AGREEMENT, SCHEDULED, with recognised prior service.
  * Bình: ESS resignation, pending.
  * Kiên: contract-expiry draft.
* **Concurrent employment**: Cao Thị Ngọc also works for MFG at 50 %; her change of PIT primary employment is pending.
* **Statutory reports**: last month's labour fluctuation report for HQ is submitted with a receipt; the June 2026 labour-change report is generated.

## Time & Attendance (`attendance.mjs`)

Dates are relative to the run day: **P0** = the previous month, which is closed, and **C** = the current month up to
yesterday, which stays open. dev-reset creates the punch and timesheet partitions from the previous month onward, so
older punches are not possible.

* **Holidays**: tenant calendar `VN_STANDARD` (2026–2027 public holidays) for HQ and SGN. `MFG_FACTORY` adds a
  company day on the 15th of P0 for MFG. Substitute days (e.g. after Giỗ Tổ on a Sunday) are derived, not stored.
* **Schedules**
  * Shifts: HC 08:00–17:00, HC_SGN, HC_SANG (half day), and the factory shifts CA1, CA2 and CA3 (night, crosses
    midnight).
  * Weekly patterns: office Mon–Fri, SGN with Saturday morning, factory Mon–Sat per shift, part-time mornings.
  * Rules by priority: welders → CA2, MFG QC → part-time mornings, other MFG → CA1, SGN, HQ.
  * Tùng has a **MANUAL** night-shift schedule for C.
* **Devices**: 5 STANDARD-layout terminals (HQ, Ba Vì warehouse, Đà Nẵng, Bắc Ninh factory, Sài Gòn), with one
  enrolment id per employment.
* **Punches**: one CSV through Core's import `ATT_PUNCH_EXCEL` (Core → Imports shows the job). It is generated from
  each employee's work plan, with realistic jitter, a few late arrivals and early leaves, and evenings / days off
  extended for approved OT. Unmapped enrol id `9999` on BNF01 leaves 6 punches in **quarantine**.
* **Timesheet exceptions and fixes**
  * Đức: missing check-out in P0, fixed by an approved correction request.
  * Thu: missing check-in in P0, fixed by an HR admin edit.
  * An: missing check-out in C, with an ESS correction **pending** with manager.it.
  * Quân: missing check-out in C, left open.
  * Kiên: absent without leave in C (V).
  * Admin codes: Long CT (domestic trip), John CTNN (overseas trip), Kiên WFH, Lan TH for her contract suspension
    (People does not feed suspensions to T&A yet).
* **Leave**
  * Statutory VN leave types, plus ANNUAL policies per LE:
    * HQ: 14 days, carry 5 days for 3 months, then FORFEIT.
    * MFG: 12 days, carry 3 days, then ENCASH.
    * SGN: 12 days, carry 5 days for 6 months, then FLAG.
  * Monthly accrual from 2025-07, the 2025 year end and the carry expiry have run. John has a +2-day HR adjustment.
  * Approved requests:
    * An: 2 days annual leave.
    * Thu: half a day (PM).
    * Hải: 3 days SI sick leave with C65 certificate data.
    * Yến: 3 days marriage leave.
    * Tùng: 1 day unpaid leave.
    * Bình: 1 day annual leave in C.
  * Pending requests:
    * Hùng: annual leave, with hr.admin.
    * Hạnh: maternity leave from 2027-01-11, with hr.admin.
    * An: annual leave submitted through ESS, with manager.it.
  * Rejected: Kiên's annual leave.
* **Overtime** (paper consent, approved through workflow `ATT_OT_MGR`)
  * An: three evenings in P0.
  * Đức: a Saturday (an OFF day).
  * Tùng and Hải: a Sunday group request (rest day).
  * Hải: night OT after CA2. In C, his Sundays cross the **40 h monthly cap** (a warning, then an override with a
    reason).
  * An: OT created without consent, consented by An in ESS, then submitted. It is **pending** with manager.it.
* **Workflows**: `ATT_LEAVE_MGR`, `ATT_OT_MGR` and `ATT_CORR_MGR` go to the line manager. When a unit has no manager,
  as in MFG, they go to the legal entity's HR admin.
* **ESS**: role `ESS_ATT` (SELF scope: `att.ess.view`, leave, corrections, OT consent) for `employee` and `employee2`.
* **Periods** (Payroll's pay groups `HQ_MONTHLY` SCHEDULE_DAYS, `MFG_MONTHLY` FIXED_DAYS 26, `SGN_MONTHLY` FIXED_DAYS 24)
  * P0 HQ: closed and **LOCKED**: the HQ payroll run held it on submit and locked it when approved.
  * P0 MFG: closed and **held** by the submitted MFG run.
  * P0 SGN: **CLOSED**; the SGN run is only calculated.
  * Waivable checklist items, such as the quarantined punches, are waived with a reason.
  * C and the next month: OPEN.

## Payroll (`payroll.mjs`)

Runs in two parts: the **setup** before T&A, the **processing** after it. Every step looks its record up first, so a
re-run adds nothing twice. Amounts follow the 2026 legal values of `dev/legal-parameters.json`.

* **Pay groups**: `HQ_MONTHLY`, `MFG_MONTHLY`, `SGN_MONTHLY` (monthly, paid on the 5th of the next month), with the
  run-approval workflow `PAY_RUN_HR` (one HR admin step). Their pay calendars for the current and next year are
  published, one assignment rule per pay group, and every employment is assigned from its hire date.
* **Compensation**
  * Components `BONUS_KPI`, `OT_MEAL`, `DED_UNIFORM`, `DED_DAMAGE` (besides the PIT-preset allowances People needs).
  * Salary structure `CC_VAN_PHONG` (HQ): lunch, phone, KPI bonus.
  * Pay scale `BL_NHA_MAY` (MFG, amounts for G1–G2, 4 steps each).
  * Grade bands G1–G6.
* **Inputs of P0**: KPI bonuses for Hùng, Mai, Thu, Đức, John and Yến; overtime meals for Long, Tùng, Hải and Ngọc
  (MFG); a uniform deduction for Hải.
* **Runs of P0**
  * HQ: **APPROVED**. hr.admin approved it through the workflow.
  * MFG: **SUBMITTED**, waiting for hr.admin.
  * SGN: **CALCULATED**.
  * Lan's suspension shows as an unpaid line.
* **Outputs of the HQ run**
  * Payslips issued and published: `employee` (An) sees his in ESS.
  * Bank file from template `VCB_SALARY_CSV`, paid from the HQ salary account (Vietcombank).
  * GL mappings on TT200 accounts and the journal of the run.
  * SI declaration D02-LT of P0.
* **Loans**
  * Thu: salary advance of 5,000,000 in one instalment.
  * Tùng: loan of 24,000,000 in 12 instalments.
  * Hải: damage-compensation order of 500,000 a month, up to 3,000,000.
* **Casual income**: payee Nguyễn Thị Hoa (translator), paid 8,000,000 with 10 % PIT withheld.
* **Final settlement**: Đức (mutual agreement), opened.

## Dev-only backend stand-ins (profile `dev`, `backend/src/app/src/main/java/vn/yourhrm/dev`)

The SaaS platform module does not exist yet. Without these stand-ins People refuses hires, PII and uploads:

| Class | Replaces | Notes |
|---|---|---|
| `DevLegalParameters` | Legal Parameter Service | Values in `dev/legal-parameters.json`: the integration tests' example values, all `[verify-legal]` |
| `DevKeys` | Keyring / key service | Keys are derived from a dev secret, so they survive restarts. Offers NO protection |
| `DevObjectStorage`, `DevStorageController` | Object storage + malware scan | Files go to `~/.yourhrm/dev-storage`; every upload is reported CLEAN; signed links are served under `/api/v1/dev/storage` |
| `DevReleaseJob` | Release job (catalogue upsert) | Runs as `yhrm_platform` at start-up |
| `DevTenantProvisioner` | `TenantProvisioned` consumer | Creates system roles and default types/categories for the dev tenant |
| `DevPayrollController` | Payroll module (`pay.PayCalendarPublished`, `PayGroupAssigned`, `PayrollRunStatusChanged`, close hold) | Only used when Payroll's pay groups are missing (T&A seeded alone). `POST /api/v1/dev/payroll/{pay-calendars,pay-group-assignments,holds,run-status}` hand the payload to T&A's `PayrollInbound` / `AttendanceResults`; needs `att.period.close` (tenant-wide) |

`dev/legal-parameters.json` also carries the T&A keys (`LABOUR.*`, `LEAVE.*`, with the integration tests' values, all
`[verify-legal]`). Without them, OT checks and leave policies refuse with `legal-parameter-missing`. The Payroll keys
come from the 2026 golden pack (`payroll/golden/legal/brd-2026.yaml`): `INSURANCE.*`, `PIT.*`, `OT.*`, `TRADE_UNION.*`,
`LABOUR.SEVERANCE.*`, plus `RETENTION.*` and `VSS.FORM_VERSION`. Without them, run calculation fails with
`legal-parameter-missing`. The file is read at start-up, so restart the backend after changing it.

## Known limits of the local stack

* **The scheduled People jobs never run.** Nothing calls `runDaily`: there is no `@Scheduled` or HTTP trigger yet. As a result:
  * future-dated hires stay PRE_HIRE;
  * contracts never become EXPIRED;
  * SCHEDULED separations never become COMPLETED.

  The sample data therefore uses dates up to today.
* **ESS bank-account changes fail locally with `403 step-up-required`.** The dev BFF logs in with Keycloak's password
  grant, whose tokens carry no `auth_time`. Test bank changes from the HR side.
* **E-mail notifications are not sent.** No `EmailDeliveryAdapter` exists yet; in-app notifications work.
* **Only the labour contract has a template.** `scripts/sample-data/templates/HR_LABOUR_CONTRACT.html` is seeded and
  published, so **Generate** on a contract produces a real PDF/A. The `/document` and `/pdf` actions of appendices,
  decisions and reports still fail with `no-template` until their templates are added under `templates/`.
* **DOCX templates cannot be rendered to PDF.** The Gotenberg / LibreOffice converter of ADR-0015 is not deployed;
  upload DOCX templates with `outputFormat=DOCX`, or use HTML templates as this one does.
