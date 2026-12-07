// Payroll sample data (LOCAL DEVELOPMENT ONLY), in two parts around Time & Attendance:
//
//  * seedPayrollSetup (before T&A): the run-approval workflow, one monthly pay group per legal entity with its pay
//    calendars published, assignment rules and every employment assigned. Payroll hands the calendars and the
//    assignments to T&A in-process (pay.PayCalendarPublished / pay.PayGroupAssigned), so the attendance periods T&A
//    closes are the ones Payroll's runs read.
//  * seedPayroll (after T&A): components and variable inputs, a salary structure, a pay scale and grade bands, the
//    runs of the previous month (HQ approved, MFG waiting for approval, SGN calculated), payslips, a bank file, GL
//    mappings and the journal, loans and deduction orders, an SI declaration and a casual income payment.
//
// Every step looks its record up first (by code, period or employee), so a re-run adds nothing twice.
import { IDS, USERS } from './core.mjs';
import { PEOPLE } from './people.mjs';
import { ApiError, TODAY, addDays, addMonths, client, section, step, workflowApprover } from './lib.mjs';

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const list = (r) => (Array.isArray(r) ? r : r?.items ?? []);
const firstOfMonth = (d) => `${d.slice(0, 7)}-01`;
const lastOfMonth = (d) => addDays(firstOfMonth(addMonths(firstOfMonth(d), 1)), -1);
const notFound = (e) => e instanceof ApiError && e.status === 404;

const P0 = firstOfMonth(addMonths(TODAY, -1)); // previous month: the month the runs pay
const C0 = firstOfMonth(TODAY);
const YEARS = [...new Set([P0, C0, addMonths(C0, 1)].map((d) => Number(d.slice(0, 4))))];

/** The approval flow of payroll runs: one HR admin step (the owner submits, hr.admin approves). */
const RUN_FLOW = 'PAY_RUN_HR';

/** One monthly pay group per legal entity, with T&A's standard-day methods (see attendance.mjs). */
export const PAY_GROUP_DEFS = {
  HQ: { code: 'HQ_MONTHLY', nameVi: 'Lương tháng - Trụ sở Hà Nội', nameEn: 'Monthly payroll - Hanoi HQ', stdDayMethod: 'SCHEDULE_DAYS', stdDayValue: null },
  MFG: { code: 'MFG_MONTHLY', nameVi: 'Lương tháng - Nhà máy Bắc Ninh', nameEn: 'Monthly payroll - Bac Ninh factory', stdDayMethod: 'FIXED_DAYS', stdDayValue: 26 },
  SGN: { code: 'SGN_MONTHLY', nameVi: 'Lương tháng - Văn phòng Sài Gòn', nameEn: 'Monthly payroll - Saigon office', stdDayMethod: 'FIXED_DAYS', stdDayValue: 24 },
};

/** Employments of the three legal entities by sample key (`ngocMfg` = Ngọc's concurrent employment at MFG). */
async function employments(owner, LE) {
  const E = {};
  for (const [k, le] of Object.entries(LE)) {
    for (const s of await owner.get(`/people/legal-entities/${le}/employee-snapshots`, { asOf: TODAY, limit: 500 })) {
      const row = PEOPLE.find((p) => p[5] === s.person.birthDate);
      if (!row || s.employment.status === 'PENDING') continue;
      const key = row[0] === 'ngoc' && k === 'MFG' ? 'ngocMfg' : row[0];
      E[key] = { key, le: k, employmentId: s.employment.employmentId, employeeNo: s.employment.employeeNo, hireDate: s.employment.hireDate,
        status: s.employment.status, name: s.person.fullName ?? `${row[1] ?? 'Smith'} ${row[3] ?? 'John'}` };
    }
  }
  if (!Object.keys(E).length) throw new Error('no employees found: seed People first (node scripts/sample-data/seed.mjs people)');
  return E;
}

// ================================================================================================ setup (before T&A)

export async function seedPayrollSetup(owner, ctx) {
  const LE = { HQ: IDS.leHQ, MFG: IDS.leMFG, SGN: ctx.leSGN };
  ctx.payGroups = {};

  section('Payroll: run approval workflow and pay groups');
  await step(`workflow ${RUN_FLOW} (pay.RUN_APPROVAL): HR admin of the legal entity`, async () => {
    const defs = list(await owner.get('/core/workflow-definitions'));
    if (defs.some((d) => d.code === RUN_FLOW)) return 'exists';
    await owner.post('/core/workflow-definitions', { processTypeCode: 'pay.RUN_APPROVAL', code: RUN_FLOW, nameVi: 'Duyệt bảng lương: nhân sự',
      nameEn: 'Payroll run: HR admin', matchPriority: 10, conditions: {}, validFrom: '2020-01-01', onResolverFailure: 'LE_HR_ADMIN',
      steps: [{ stepKey: 'hr', nameVi: 'Nhân sự duyệt bảng lương', nameEn: 'HR admin approves', resolver: { type: 'ROLE_IN_SCOPE', params: { roleCode: 'HR_ADMIN' } }, allowReturn: true }] });
  });

  const existing = await owner.get('/payroll/pay-groups').catch(() => []);
  for (const [k, def] of Object.entries(PAY_GROUP_DEFS)) {
    if (!LE[k]) continue;
    const pg = await step(`pay group ${def.code} (${def.stdDayMethod}${def.stdDayValue ? ' ' + def.stdDayValue : ''})`, async () => {
      const found = existing.find((g) => g.code === def.code);
      if (found) return found;
      return owner.post('/payroll/pay-groups', { code: def.code, nameVi: def.nameVi, nameEn: def.nameEn, legalEntityId: LE[k], frequency: 'MONTHLY',
        periodStartDay: 1, payDay: 5, payDayMonthOffset: 1, attCloseOffsetWd: 2, approvalOffsetWd: 5, stdDayMethod: def.stdDayMethod,
        stdDayValue: def.stdDayValue, approvalFlowCode: RUN_FLOW, confidential: false });
    });
    if (!pg) continue;
    ctx.payGroups[k] = { id: pg.id, code: def.code, periods: {} };
    for (const year of YEARS) {
      await step(`pay calendar ${def.code} ${year}: generate and publish`, async () => {
        let cal = (await owner.get(`/payroll/pay-groups/${pg.id}/calendars`)).find((c) => c.calendarYear === year);
        if (!cal) cal = await owner.post(`/payroll/pay-groups/${pg.id}/calendars/${year}/generate`);
        if (cal.status !== 'PUBLISHED') cal = await owner.post(`/payroll/pay-groups/${pg.id}/calendars/${year}/publish`);
        for (const p of cal.periods) ctx.payGroups[k].periods[p.periodStart] = p.id;
        return cal.status;
      });
    }
    await step(`assignment rule: every employee of ${k} -> ${def.code}`, async () => {
      const rules = await owner.get('/payroll/pay-group-rules', { payGroupId: pg.id });
      if (rules.length) return 'exists';
      await owner.post('/payroll/pay-group-rules', { payGroupId: pg.id, priority: 500, validFrom: '2025-01-01' });
    });
  }

  section('Payroll: pay-group assignments (from the hire date)');
  const E = await step('read employments of HQ / MFG / SGN', () => employments(owner, LE));
  ctx.payEmployees = E ?? {};
  for (const e of Object.values(E ?? {})) {
    const pg = ctx.payGroups[e.le];
    if (!pg) continue;
    await step(`${e.employeeNo} ${e.name} -> ${pg.code}`, async () => {
      let current;
      try {
        current = (await owner.get('/payroll/pay-group-assignments', { employmentId: e.employmentId })).filter((a) => a.status !== 'CANCELLED');
      } catch (err) {
        // a hire still awaiting approval (Minh): Payroll learns of the employment only once People approves it
        if (notFound(err)) return 'skipped: not known to Payroll yet (hire pending approval)';
        throw err;
      }
      if (current.some((a) => a.payGroupId === pg.id)) return 'exists';
      if (current.length) return `kept: already in another pay group (${current[0].payGroupId})`;
      await owner.post('/payroll/pay-group-assignments', { employmentId: e.employmentId, payGroupId: pg.id, validFrom: e.hireDate, reasonCode: 'NEW_HIRE' });
    });
  }
}

// ================================================================================================ processing (after T&A)

/** Components the sample inputs, loans and orders use (the kernel codes BASE_SALARY, SI_EE, PIT ... are built in). */
const COMPONENTS = [
  ['BONUS_KPI', 'Thưởng KPI tháng', 'Monthly KPI bonus', 'EARNING', 'MANUAL', { pitTreatment: 'TAXABLE' }],
  ['OT_MEAL', 'Tiền ăn ca làm thêm', 'Overtime meal', 'ALLOWANCE', 'MANUAL', { pitTreatment: 'EXEMPT' }],
  ['DED_UNIFORM', 'Khấu trừ đồng phục', 'Uniform deduction', 'DEDUCTION', 'MANUAL', {}],
  ['DED_DAMAGE', 'Bồi thường thiệt hại', 'Damage compensation', 'DEDUCTION', 'MANUAL', {}],
];

/** Grade bands (min / mid / max monthly salary) of the Core grades G1-G6. */
const BANDS = [
  ['G1', 6_000_000, 8_000_000, 10_000_000], ['G2', 8_000_000, 11_000_000, 14_000_000], ['G3', 14_000_000, 20_000_000, 26_000_000],
  ['G4', 22_000_000, 30_000_000, 38_000_000], ['G5', 32_000_000, 42_000_000, 55_000_000], ['G6', 45_000_000, 60_000_000, 80_000_000],
];

/** GL mappings on TT200 accounts: expense / payable for earnings, payable / liability for deductions. */
const GL = [
  ['BASE_SALARY', '6421', '3341'], ['BONUS_KPI', '6421', '3341'], ['OT_PAY', '6421', '3341'], ['ALW_LUNCH', '6421', '3341'],
  ['ALW_PHONE', '6421', '3341'], ['SI_ER', '6421', '3383'], ['HI_ER', '6421', '3384'], ['UI_ER', '6421', '3386'], ['TU_ER', '6421', '3382'],
  ['SUSPENSION_UNPAID', '6421', '3341'], ['SI_EE', '3341', '3383'], ['HI_EE', '3341', '3384'], ['UI_EE', '3341', '3386'], ['PIT', '3341', '3335'], ['NET_PAY', '3341', '1121'],
];

export async function seedPayroll(owner, ctx) {
  const hr = client(USERS.hrAdmin);
  const approveAll = workflowApprover(owner, [hr, owner]);
  const LE = { HQ: IDS.leHQ, MFG: IDS.leMFG, SGN: ctx.leSGN };
  if (!ctx.payGroups || !Object.keys(ctx.payGroups).length) {
    console.log('\n  (no pay group: run the payroll setup first)');
    return;
  }
  const E = Object.keys(ctx.payEmployees ?? {}).length ? ctx.payEmployees : await employments(owner, LE);
  const has = (...keys) => keys.every((k) => E[k]);
  const period = (k, start = P0) => ctx.payGroups[k]?.periods[start];

  // ---------------------------------------------------------------------------------------- catalogue
  section('Payroll: components, structure, pay scale and grade bands');
  const comps = await owner.get('/payroll/components').catch(() => []);
  for (const [code, nameVi, nameEn, type, calcMethod, flags] of COMPONENTS) {
    await step(`component ${code} (${type}, ${calcMethod})`, async () => {
      let c = comps.find((x) => x.code === code);
      if (!c) c = await owner.post('/payroll/components', { code, nameVi, nameEn, type, contractAllowance: false });
      const history = await owner.get(`/payroll/components/${c.id}/versions/history`);
      if (history.some((h) => h.version.status === 'ACTIVE')) return 'exists';
      const v = history[0]?.version ?? await owner.post(`/payroll/components/${c.id}/versions`, { validFrom: '2025-01-01', calcMethod,
        currencyCode: 'VND', roundingMode: 'HALF_UP', roundingUnit: 1, displayOrder: 50, showOnPayslip: true,
        flags: { pitTreatment: 'TAXABLE', grossNetScope: 'BOTH', ...flags } });
      await owner.post(`/payroll/components/${c.id}/versions/${v.id}/activate`, { version: v.version, closeOpenEnded: true });
    });
  }

  const grade = ctx.grade ?? {};
  await step(`grade bands G1-G6 (every legal entity) from 2025-01-01`, async () => {
    const bands = await owner.get('/payroll/grade-bands');
    let n = 0;
    for (const [code, min, mid, max] of BANDS) {
      if (!grade[code] || bands.some((b) => b.gradeId === grade[code])) continue;
      await owner.post('/payroll/grade-bands', { gradeId: grade[code], legalEntityId: null, min, mid, max, validFrom: '2025-01-01', closePrevious: false });
      n++;
    }
    return `${n} created`;
  });
  await step('pay scale BL_NHA_MAY (MFG, amounts by grade and step)', async () => {
    let s = (await owner.get('/payroll/pay-scales')).find((x) => x.code === 'BL_NHA_MAY');
    if (!s) s = await owner.post('/payroll/pay-scales', { code: 'BL_NHA_MAY', name: 'Bảng lương công nhân Nhà máy Bắc Ninh', legalEntityId: LE.MFG,
      scaleType: 'AMOUNT', registeredRef: 'Đã thông báo Sở LĐTBXH Bắc Ninh 01/2025 (mẫu)' });
    if ((await owner.get(`/payroll/pay-scales/${s.id}/steps`)).length) return 'exists';
    for (const [code, amounts] of [['G1', [6_200_000, 6_510_000, 6_840_000, 7_180_000]], ['G2', [7_500_000, 7_880_000, 8_270_000, 8_680_000]]]) {
      for (const [i, amount] of amounts.entries()) {
        if (!grade[code]) continue;
        await owner.post(`/payroll/pay-scales/${s.id}/steps`, { gradeId: grade[code], stepCode: `${code}_B${i + 1}`, stepNo: i + 1, amount,
          monthsToNextStep: 24, validFrom: '2025-01-01', closePrevious: false });
      }
    }
  });
  await step('salary structure CC_VAN_PHONG (HQ office staff): lunch, phone, KPI bonus', async () => {
    let s = list(await owner.get('/payroll/salary-structures')).find((x) => x.code === 'CC_VAN_PHONG');
    if (!s) s = await owner.post('/payroll/salary-structures', { code: 'CC_VAN_PHONG', name: 'Cơ cấu lương khối văn phòng Hà Nội',
      criteria: { legalEntityId: LE.HQ, payGroupId: ctx.payGroups.HQ?.id ?? null }, priority: 100, validFrom: '2025-01-01' });
    if (s.status === 'ACTIVE') return 'exists';
    const all = await owner.get('/payroll/components');
    const id = (code) => all.find((c) => c.code === code)?.id;
    const lines = [['ALW_LUNCH', 730_000, 10, true], ['ALW_PHONE', 500_000, 20, false], ['BONUS_KPI', null, 30, false]]
      .filter(([code]) => id(code)).map(([code, defaultAmount, calcOrder, mandatory]) => ({ componentId: id(code), defaultAmount, calcOrder, mandatory }));
    s = await owner.put(`/payroll/salary-structures/${s.id}/lines`, { lines, version: s.version });
    await owner.post(`/payroll/salary-structures/${s.id}/status`, { status: 'ACTIVE', version: s.version });
  });

  // ---------------------------------------------------------------------------------------- attendance
  section(`Payroll: attendance of ${P0.slice(0, 7)} closed in T&A for every pay group`);
  for (const [k, pg] of Object.entries(ctx.payGroups)) {
    await step(`${pg.code} ${P0.slice(0, 7)}: attendance period closed`, async () => {
      const p = list(await owner.get('/attendance/attendance-periods', { legalEntityId: LE[k], from: P0, to: lastOfMonth(P0) }))
        .find((x) => x.payGroupId === pg.id && x.periodStart === P0);
      if (!p) throw new Error('T&A has no period for this pay group: the pay calendar did not reach T&A');
      if (['CLOSED', 'LOCKED'].includes(p.status)) return p.status;
      if (p.status === 'OPEN') await owner.post(`/attendance/attendance-periods/${p.id}/review`);
      const cl = await owner.get(`/attendance/attendance-periods/${p.id}/checklist`);
      const waive = cl.items.filter((i) => i.count > 0 && i.waivable).map((i) => i.code);
      const r = await owner.post(`/attendance/attendance-periods/${p.id}/close`, waive.length ? { waive, waiveReason: 'Đã rà soát (dữ liệu mẫu)' } : {});
      await sleep(500); // AttendancePeriodClosed reaches Payroll after commit
      return `v${r.version}`;
    });
  }

  // ---------------------------------------------------------------------------------------- variable inputs
  section(`Payroll: variable inputs of ${P0.slice(0, 7)}`);
  const inputs = {
    HQ: [['hung', 'BONUS_KPI', 5_000_000], ['mai', 'BONUS_KPI', 4_000_000], ['thu', 'BONUS_KPI', 2_000_000], ['duc', 'BONUS_KPI', 3_000_000],
      ['long', 'OT_MEAL', 450_000], ['john', 'BONUS_KPI', 6_000_000]],
    MFG: [['tung', 'OT_MEAL', 300_000], ['hai', 'OT_MEAL', 450_000], ['hai', 'DED_UNIFORM', 250_000], ['ngocMfg', 'OT_MEAL', 200_000]],
    SGN: [['yen', 'BONUS_KPI', 2_500_000]],
  };
  for (const [k, rows] of Object.entries(inputs)) {
    const pid = period(k);
    const usable = rows.filter(([key]) => E[key]?.le === k);
    if (!pid || !usable.length) continue;
    await step(`${ctx.payGroups[k].code}: ${usable.length} inputs (${[...new Set(usable.map((r) => r[1]))].join(', ')})`, async () => {
      const current = list(await owner.get(`/payroll/pay-periods/${pid}/inputs`));
      if (current.some((i) => i.status !== 'CANCELLED')) return 'exists';
      await owner.post(`/payroll/pay-periods/${pid}/inputs`, { rows: usable.map(([key, componentCode, amount]) =>
        ({ employmentId: E[key].employmentId, componentCode, amount, targetRunType: 'REGULAR', sourceType: 'MANUAL' })) });
    });
  }

  // ---------------------------------------------------------------------------------------- runs
  section(`Payroll: regular runs of ${P0.slice(0, 7)} (HQ approved, MFG submitted, SGN calculated)`);
  const runs = {};
  const target = { HQ: 'APPROVED', MFG: 'SUBMITTED', SGN: 'CALCULATED' };
  for (const [k, stage] of Object.entries(target)) {
    const pg = ctx.payGroups[k];
    const pid = period(k);
    if (!pg || !pid) continue;
    runs[k] = await step(`${pg.code} ${P0.slice(0, 7)}: create, calculate${stage !== 'CALCULATED' ? ', submit' : ''}${stage === 'APPROVED' ? ', approve' : ''}`, async () => {
      let run = list(await owner.get('/payroll/runs', { payGroupId: pg.id, payPeriodId: pid, runType: 'REGULAR' }))
        .find((r) => !['CANCELLED'].includes(r.status));
      if (!run) run = await owner.post('/payroll/runs', { payGroupId: pg.id, payPeriodId: pid, runType: 'REGULAR' });
      if (['DRAFT', 'CALCULATED'].includes(run.status) && run.status !== 'CALCULATED') run = await owner.post(`/payroll/runs/${run.id}/calculate`);
      for (let i = 0; i < 60 && ['SNAPSHOTTING', 'CALCULATING'].includes(run.phase ?? run.status); i++) {
        await sleep(1000);
        run = await owner.get(`/payroll/runs/${run.id}`);
      }
      if (run.status !== 'CALCULATED' && stage !== 'CALCULATED' && !['SUBMITTED', 'APPROVED', 'PAID', 'CLOSED'].includes(run.status)) {
        throw new Error(`run ${run.status} ${run.phase ?? ''} ${run.error ?? ''}`);
      }
      if (stage === 'CALCULATED') return run;
      if (run.status === 'CALCULATED') run = await owner.post(`/payroll/runs/${run.id}/submit`);
      if (stage === 'APPROVED' && run.status === 'SUBMITTED') {
        await approveAll(run.workflowInstanceId ?? run);
        run = await owner.get(`/payroll/runs/${run.id}`);
      }
      return run;
    });
    if (runs[k]) console.log(`      ${runs[k].status}: ${runs[k].totals?.headcount ?? '?'} employees, net ${Number(runs[k].totals?.net ?? 0).toLocaleString('vi-VN')}`);
  }
  const hqRun = runs.HQ?.status === 'APPROVED' ? runs.HQ : null;

  // ---------------------------------------------------------------------------------------- outputs of the HQ run
  section('Payroll: payslips, bank file and GL journal of the approved HQ run');
  if (!hqRun) console.log('  (the HQ run is not approved: payslips, bank file and journal skipped)');
  if (hqRun) {
    await step('issue payslips', async () => {
      const r = await owner.post(`/payroll/payslips/runs/${hqRun.id}/issue`);
      return JSON.stringify(r);
    });
  }

  const bankAccount = await step('HQ payer bank account (Vietcombank)', async () => {
    const accounts = await owner.get(`/core/legal-entities/${LE.HQ}/bank-accounts`);
    if (accounts.length) return accounts[0];
    return owner.post(`/core/legal-entities/${LE.HQ}/bank-accounts`, { bankCode: 'VCB', accountNo: '0011004455667', accountName: 'CONG TY YOURHRM',
      currencyCode: 'VND', purpose: 'SALARY', isDefault: true });
  });
  const template = await step('bank file template VCB_SALARY_CSV (active)', async () => {
    let t = (await owner.get('/payroll/bank-file-templates')).find((x) => x.code === 'VCB_SALARY_CSV');
    if (!t) {
      t = await owner.post('/payroll/bank-file-templates', { code: 'VCB_SALARY_CSV', bankCode: 'VCB', name: 'Vietcombank - chi lương CSV',
        fileFormat: 'CSV', transferScope: 'BOTH', encoding: 'UTF-8', layout: { diacritics: false, columnHeader: true, delimiter: ',',
          dateFormat: 'dd/MM/yyyy', amountScale: 0, detail: [{ name: 'STT', source: 'LINE_NO' }, { name: 'So tai khoan', source: 'ACCOUNT_NO' },
            { name: 'Ten nguoi nhan', source: 'PAYEE_NAME' }, { name: 'Ma ngan hang', source: 'BANK_CODE' }, { name: 'So tien', source: 'AMOUNT' },
            { name: 'Noi dung', source: 'DESCRIPTION' }] } });
    }
    if (t.status !== 'ACTIVE') t = await owner.put(`/payroll/bank-file-templates/${t.id}/status`, { status: 'ACTIVE', version: t.version });
    return t;
  });
  if (hqRun && template) {
    await step('bank payment file of the HQ run', async () => {
      const files = list(await owner.get(`/payroll/runs/${hqRun.id}/bank-files`));
      if (files.some((f) => f.status !== 'CANCELLED')) return 'exists';
      const r = await owner.post(`/payroll/runs/${hqRun.id}/bank-files`, { templateId: template.id, payerBankAccountId: bankAccount?.id ?? null,
        paymentDate: addDays(lastOfMonth(P0), 5) });
      return JSON.stringify(r).slice(0, 120);
    });
  }

  await step('GL mappings (TT200): kernel lines, then every unmapped component by type', async () => {
    const existing = await owner.get('/payroll/gl-mappings', { legalEntityId: LE.HQ });
    let n = 0;
    for (const [componentCode, debitAccount, creditAccount] of GL) {
      if (existing.some((m) => m.componentCode === componentCode)) continue;
      try {
        await owner.post('/payroll/gl-mappings', { legalEntityId: null, componentCode, costCategory: 'ANY', chartOfAccounts: 'TT200',
          debitAccount, creditAccount, segmentRules: { cost_centre: 'DEBIT' }, validFrom: '2025-01-01' });
        n++;
      } catch (e) {
        console.log(`      ${componentCode}: ${e.message.slice(0, 160)}`);
      }
    }
    // every other posting component by its type: earnings and allowances to salary expense, deductions to other
    // receivables, employer contributions to SI payable
    const byType = { EARNING: ['6421', '3341'], ALLOWANCE: ['6421', '3341'], DEDUCTION: ['3341', '1388'], EMPLOYER_CONTRIBUTION: ['6421', '3383'] };
    const special = { TU_EE: ['3341', '3382'], PIT_FINALISATION: ['3341', '3335'] };
    for (const u of await owner.get('/payroll/gl-mappings/unmapped', { legalEntityId: LE.HQ, asOf: lastOfMonth(P0) })) {
      const [debitAccount, creditAccount] = special[u.componentCode] ?? byType[u.componentType] ?? [];
      if (!debitAccount) continue;
      await owner.post('/payroll/gl-mappings', { legalEntityId: null, componentCode: u.componentCode, costCategory: 'ANY', chartOfAccounts: 'TT200',
        debitAccount, creditAccount, segmentRules: { cost_centre: 'DEBIT' }, validFrom: '2025-01-01' });
      n++;
    }
    return `${n} created`;
  });
  if (hqRun) {
    await step('GL journal of the HQ run', async () => {
      const js = await owner.get(`/payroll/runs/${hqRun.id}/gl-journals`);
      if (js.length) return 'exists';
      const j = await owner.post(`/payroll/runs/${hqRun.id}/gl-journals`, { postingDate: lastOfMonth(P0) });
      return `${j.lines?.length ?? '?'} lines`;
    });
  }

  // ---------------------------------------------------------------------------------------- loans and orders
  section('Payroll: loans, advances and deduction orders');
  const loans = [
    ['thu', 'SALARY_ADVANCE', 'TU-2026-001', 5_000_000, 1, C0, 'Tạm ứng lương tháng'],
    ['tung', 'LOAN', 'VAY-2026-001', 24_000_000, 12, C0, 'Vay mua xe máy, trả góp 12 tháng'],
  ];
  for (const [key, loanType, loanNo, principal, installmentCount, startMonth, note] of loans) {
    if (!has(key)) continue;
    await step(`${loanType} ${loanNo}: ${E[key].name} ${principal.toLocaleString('vi-VN')} in ${installmentCount}`, async () => {
      const mine = list(await owner.get('/payroll/loans', { employmentId: E[key].employmentId }));
      let l = mine.find((x) => x.loanNo === loanNo);
      if (!l) l = await owner.post('/payroll/loans', { employmentId: E[key].employmentId, loanType, loanNo, principal, installmentCount, startMonth, note });
      if (l.status === 'DRAFT') l = await owner.post(`/payroll/loans/${l.id}/submit`, undefined, { version: l.version });
      return l.status;
    });
  }
  const orderOf = has('hai') ? 'hai' : Object.keys(E).find((k) => E[k].le === 'MFG');
  if (orderOf) {
    await step(`deduction order DAMAGE_COMPENSATION: ${E[orderOf].name} 500.000/month up to 3.000.000`, async () => {
      const orders = list(await owner.get('/payroll/deduction-orders', { employmentId: E[orderOf].employmentId }));
      if (orders.some((o) => o.referenceNo === 'BT-2026-07')) return 'exists';
      await owner.post('/payroll/deduction-orders', { employmentId: E[orderOf].employmentId, orderType: 'DAMAGE_COMPENSATION', componentCode: 'DED_DAMAGE',
        amountType: 'FIXED', amount: 500_000, capPct: 30, totalAmount: 3_000_000, priority: 50, fromMonth: C0, referenceNo: 'BT-2026-07',
        note: 'Làm hỏng thiết bị, khấu trừ dần theo biên bản' });
    });
  }

  // ---------------------------------------------------------------------------------------- statutory and ESS
  section('Payroll: payslips published, SI declaration, casual income, final settlement');
  if (hqRun) {
    await step('publish the payslips due (pay date reached): ESS shows them', async () => JSON.stringify(await owner.post('/payroll/payslips/publish-due')));
    await step(`SI declaration D02-LT of HQ ${P0.slice(0, 7)}`, async () => {
      const ds = await owner.get('/payroll/si-declarations', { legalEntityId: LE.HQ, month: P0 });
      if (list(ds).some((d) => d.formCode === 'D02_LT')) return 'exists';
      const d = await owner.post('/payroll/si-declarations/generate', { legalEntityId: LE.HQ, month: P0, formCode: 'D02_LT' });
      return `${d.lineCount ?? d.lines?.length ?? '?'} lines`;
    });
  }
  const payee = await step('casual payee: Nguyễn Thị Hoa (freelance translator, resident)', async () => {
    const found = (await owner.get('/payroll/casual/payees', { name: 'Nguyễn Thị Hoa' })).find((x) => x.fullName === 'Nguyễn Thị Hoa');
    if (found) return found;
    return owner.post('/payroll/casual/payees', { fullName: 'Nguyễn Thị Hoa', idDocType: 'CCCD', nationalId: '001195033221', taxCode: '8019533221',
      residency: 'RESIDENT', address: 'Cầu Giấy, Hà Nội', email: 'hoa.nguyen@example.vn', bankCode: 'TCB', accountNo: '19033221001',
      hrPersonId: null, status: null, version: null });
  });
  if (payee) {
    await step('casual payment 8.000.000 (translation contract), approved and paid: 10 % PIT withheld', async () => {
      const ps = await owner.get('/payroll/casual/payments', { casualPayeeId: payee.id });
      if (ps.length) return 'exists';
      let pay = await owner.post('/payroll/casual/payments', { casualPayeeId: payee.id, legalEntityId: LE.HQ, paymentDate: addDays(P0, 19),
        contractRef: 'HĐDV-2026-031', description: 'Dịch tài liệu quy chế lương sang tiếng Anh', grossAmount: 8_000_000, costCentreId: null, version: null });
      pay = await owner.post(`/payroll/casual/payments/${pay.id}/approve`, { version: pay.version });
      pay = await owner.post(`/payroll/casual/payments/${pay.id}/paid`, { version: pay.version });
      return pay.status;
    });
  }
  if (has('duc')) {
    await step(`final settlement of ${E.duc.name} (mutual agreement): opened, severance computed`, async () => {
      const open = (await owner.get('/payroll/final-settlements', { legalEntityId: LE.HQ })).find((s) => s.employmentId === E.duc.employmentId && s.status !== 'CANCELLED');
      if (open) return `exists (${open.status})`;
      const sep = await owner.get(`/people/employments/${E.duc.employmentId}/separation`).catch(() => null);
      const lastWorkingDate = (sep?.separation ?? sep)?.lastWorkingDate ?? addDays(TODAY, 19);
      const s = await owner.post('/payroll/final-settlements', { employmentId: E.duc.employmentId, terminationDate: addDays(lastWorkingDate, 1),
        lastWorkingDate, reasonCode: 'MUTUAL_AGREEMENT', initiatedBy: 'MUTUAL', noticeShortfallDays: 0 });
      return s.status;
    });
  }
}
