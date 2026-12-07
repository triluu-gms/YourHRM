// Time & Attendance sample data (LOCAL DEVELOPMENT ONLY): holiday calendars, shifts, weekly patterns and assignment
// rules, devices and enrolment mappings, leave types / policies / balances, leave and overtime requests through the
// real workflows, a punch file imported through Core's import engine, admin edits and correction requests, and the
// attendance periods of the previous month closed (one locked by "Payroll") with the current month left open.
//
// Window: the previous month (closed) and the current month up to yesterday (open). dev-reset creates the punch /
// timesheet partitions from the previous month on, so older punches would be refused (`punch-month-not-open`).
// Pay calendars and pay-group assignments come from Payroll (payroll.mjs seedPayrollSetup runs first), and Payroll's
// runs hold and lock the closed periods. Without Payroll's pay groups (ctx.payGroups) the dev-only stand-in
// `/api/v1/dev/payroll/*` (backend/src/app/src/main/java/vn/yourhrm/dev/DevPayrollController.java) fakes all four.
import { createHash } from 'node:crypto';
import { IDS, USERS } from './core.mjs';
import { PEOPLE } from './people.mjs';
import { ApiError, TODAY, addDays, addMonths, client, section, step, workflowApprover } from './lib.mjs';

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const REASON = 'Dữ liệu mẫu';

/** A stable UUID per name, so a re-run re-delivers the same Payroll event ids (the inbox answers DUPLICATE). */
function stableId(name) {
  const h = createHash('sha256').update(`yourhrm-sample:${name}`).digest('hex');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-8${h.slice(13, 16)}-a${h.slice(17, 20)}-${h.slice(20, 32)}`;
}
/** Deterministic 0..1 per key: the punch file is the same on every run. */
const rnd = (...k) => parseInt(createHash('md5').update(k.join('|')).digest('hex').slice(0, 8), 16) / 0xffffffff;
const firstOfMonth = (d) => `${d.slice(0, 7)}-01`;
const lastOfMonth = (d) => addDays(firstOfMonth(addMonths(firstOfMonth(d), 1)), -1);
const dow = (d) => new Date(`${d}T00:00:00Z`).getUTCDay(); // 0 = Sunday
const hm = (min) => `${String(Math.floor(((min % 1440) + 1440) % 1440 / 60)).padStart(2, '0')}:${String(((min % 60) + 60) % 60).padStart(2, '0')}`;
const minutes = (t) => Number(t.slice(0, 2)) * 60 + Number(t.slice(3, 5));
/** A Vietnam wall-clock time as the UTC instant the API takes. */
const instant = (date, time) => new Date(`${date}T${time}:00+07:00`).toISOString();

const P0 = firstOfMonth(addMonths(TODAY, -1)); // previous month: closed
const P0_END = lastOfMonth(P0);
const C0 = firstOfMonth(TODAY); // current month: open
const C_END = lastOfMonth(C0);
const YESTERDAY = addDays(TODAY, -1);

// ------------------------------------------------------------------------------------------- catalogue

/** VN public holidays (BLLĐ 2019 Art. 112) [verify-legal]; lunar dates converted. Substitute days are derived. */
const VN_HOLIDAYS = [
  ['2026-01-01', 'TET_DL', 'Tết Dương lịch', 'New Year'],
  ...['2026-02-16', '2026-02-17', '2026-02-18', '2026-02-19', '2026-02-20'].map((d, i) =>
    [d, `TET_AL_${i + 1}`, `Tết Nguyên đán (ngày ${i + 1})`, `Lunar New Year (day ${i + 1})`]),
  ['2026-04-26', 'GIO_TO', 'Giỗ Tổ Hùng Vương (10/3 âm lịch)', 'Hung Kings Commemoration', 3, 10],
  ['2026-04-30', 'GIAI_PHONG', 'Ngày Chiến thắng 30/4', 'Reunification Day'],
  ['2026-05-01', 'QT_LD', 'Ngày Quốc tế Lao động', 'International Labour Day'],
  ['2026-09-01', 'QK_1', 'Quốc khánh (ngày liền kề)', 'National Day (adjacent day)'],
  ['2026-09-02', 'QK_2', 'Quốc khánh 2/9', 'National Day'],
  ['2027-01-01', 'TET_DL', 'Tết Dương lịch', 'New Year'],
  ...['2027-02-05', '2027-02-06', '2027-02-07', '2027-02-08', '2027-02-09'].map((d, i) =>
    [d, `TET_AL_${i + 1}`, `Tết Nguyên đán (ngày ${i + 1})`, `Lunar New Year (day ${i + 1})`]),
  ['2027-04-16', 'GIO_TO', 'Giỗ Tổ Hùng Vương (10/3 âm lịch)', 'Hung Kings Commemoration', 3, 10],
  ['2027-04-30', 'GIAI_PHONG', 'Ngày Chiến thắng 30/4', 'Reunification Day'],
  ['2027-05-01', 'QT_LD', 'Ngày Quốc tế Lao động', 'International Labour Day'],
  ['2027-09-02', 'QK_2', 'Quốc khánh 2/9', 'National Day'],
  ['2027-09-03', 'QK_1', 'Quốc khánh (ngày liền kề)', 'National Day (adjacent day)'],
];
const MFG_COMPANY_DAY = [`${P0.slice(0, 7)}-15`, 'NGAY_TL', 'Ngày thành lập Nhà máy Bắc Ninh', 'Factory foundation day'];

// code, nameVi, start, end, std hours, day value, breaks [start, end, paid]
const SHIFTS = [
  ['HC', 'Hành chính 08:00-17:00', '08:00', '17:00', 8, 1, [['12:00', '13:00', false]]],
  ['HC_SGN', 'Hành chính Sài Gòn 08:30-17:30', '08:30', '17:30', 8, 1, [['12:00', '13:00', false]]],
  ['HC_SANG', 'Nửa ngày sáng 08:00-12:00', '08:00', '12:00', 4, 0.5, []],
  ['CA1', 'Ca 1 (06:00-14:00)', '06:00', '14:00', 8, 1, [['10:00', '10:30', true]]],
  ['CA2', 'Ca 2 (14:00-22:00)', '14:00', '22:00', 8, 1, [['18:00', '18:30', true]]],
  ['CA3', 'Ca 3 - ca đêm (22:00-06:00)', '22:00', '06:00', 8, 1, [['02:00', '02:45', true]]],
];
const SHIFT = Object.fromEntries(SHIFTS.map(([code, , start, end]) => [code, { start, end }]));

// code, nameVi, shift per ISO weekday Mon..Sun (null = REST on Sunday, 'OFF' = non-working Saturday)
const PATTERNS = [
  ['VP_T2_T6', 'Văn phòng thứ 2 - thứ 6', ['HC', 'HC', 'HC', 'HC', 'HC', 'OFF', null]],
  ['SGN_T2_T7', 'Văn phòng Sài Gòn, sáng thứ 7', ['HC_SGN', 'HC_SGN', 'HC_SGN', 'HC_SGN', 'HC_SGN', 'HC_SANG', null]],
  ['XUONG_CA1', 'Xưởng ca 1, thứ 2 - thứ 7', ['CA1', 'CA1', 'CA1', 'CA1', 'CA1', 'CA1', null]],
  ['XUONG_CA2', 'Xưởng ca 2, thứ 2 - thứ 7', ['CA2', 'CA2', 'CA2', 'CA2', 'CA2', 'CA2', null]],
  ['XUONG_CA3', 'Xưởng ca đêm, thứ 2 - thứ 7', ['CA3', 'CA3', 'CA3', 'CA3', 'CA3', 'CA3', null]],
  ['BAN_TG_SANG', 'Bán thời gian buổi sáng', ['HC_SANG', 'HC_SANG', 'HC_SANG', 'HC_SANG', 'HC_SANG', 'OFF', null]],
];
const ANCHOR_MONDAY = '2025-06-30';

// code, name, terminal, vendor, model, LE key, location code
const DEVICES = [
  ['HN-HO-01', 'Máy chấm công Trụ sở Hà Nội - sảnh tầng 1', 'HNHO01', 'ZKTeco', 'SpeedFace-V5L', 'HQ', 'HN-HO'],
  ['HN-BV-01', 'Máy chấm công Kho Ba Vì', 'HNBV01', 'ZKTeco', 'MB460', 'HQ', 'HN-BV'],
  ['DN-BR-01', 'Máy chấm công Chi nhánh Đà Nẵng', 'DNBR01', 'ZKTeco', 'MB460', 'HQ', 'DN-BR'],
  ['BN-FAC-01', 'Máy chấm công cổng Nhà máy Bắc Ninh', 'BNF01', 'Hikvision', 'DS-K1T671', 'MFG', 'BN-FAC'],
  ['HCM-HO-01', 'Máy chấm công Văn phòng Sài Gòn', 'HCM01', 'ZKTeco', 'SpeedFace-V5L', 'SGN', 'HCM-HO'],
];

// LE key -> pay group (Payroll's, stood in here), standard-day method and value
const PAY_GROUPS = {
  HQ: { id: stableId('pay-group:HQ'), method: 'SCHEDULE_DAYS', value: null },
  MFG: { id: stableId('pay-group:MFG'), method: 'FIXED_DAYS', value: 26 },
  SGN: { id: stableId('pay-group:SGN'), method: 'FIXED_DAYS', value: 24 },
};

export async function seedAttendance(owner, ctx) {
  const hr = client(USERS.hrAdmin);
  const itManager = client(USERS.itManager);
  const salesManager = client(USERS.salesManager);
  const approveAll = workflowApprover(owner, [itManager, salesManager, hr, owner]);
  const LE = { HQ: IDS.leHQ, MFG: IDS.leMFG, SGN: ctx.leSGN };
  const leKey = Object.fromEntries(Object.entries(LE).map(([k, v]) => [v, k]));
  const list = (r) => (Array.isArray(r) ? r : r?.items ?? []);

  // ------------------------------------------------------------------------------------------ employees
  section('Attendance: employees in T&A (People snapshots)');
  const E = {};
  await step(`read employments of HQ / MFG / SGN as of ${TODAY}`, async () => {
    for (const [k, le] of Object.entries(LE)) {
      for (const s of await owner.get(`/people/legal-entities/${le}/employee-snapshots`, { asOf: TODAY, limit: 500 })) {
        const row = PEOPLE.find((p) => p[5] === s.person.birthDate);
        if (!row) continue;
        const key = row[0] === 'ngoc' && k === 'MFG' ? 'ngocMfg' : row[0];
        const a = s.primaryAssignment ?? s.assignments?.[0];
        E[key] = { key, le: k, employmentId: s.employment.employmentId, personId: s.employment.personId,
          employeeNo: s.employment.employeeNo, hireDate: s.employment.hireDate, locationId: a?.locationId,
          assignmentKey: a?.assignmentKey, name: s.person.fullName ?? `${row[1] ?? 'Smith'} ${row[3] ?? 'John'}` };
      }
    }
    if (!Object.keys(E).length) throw new Error('no employees found: seed People first (node scripts/sample-data/seed.mjs)');
    // People's snapshot also lists a hire still awaiting approval (Minh): T&A learns of it only once it is approved
    for (const [k, e] of Object.entries(E)) {
      try {
        await owner.get(`/attendance/employments/${e.employmentId}/schedule-assignments`);
      } catch (err) {
        if (!(err instanceof ApiError) || err.status !== 404) throw err;
        delete E[k];
      }
    }
    return Object.keys(E).length;
  });
  const has = (...keys) => keys.every((k) => E[k]);

  // ------------------------------------------------------------------------------------------ holidays
  section('Attendance: holiday calendars');
  const calendars = list(await owner.get('/attendance/holiday-calendars'));
  async function calendar(code, nameVi, nameEn, dates, assignTo) {
    let cal = calendars.find((c) => c.code === code);
    if (cal) return cal;
    cal = await owner.post('/attendance/holiday-calendars', { code, nameVi, nameEn });
    for (const [holidayDate, holidayCode, vi, en, lunarMonth, lunarDay] of dates) {
      await owner.post(`/attendance/holiday-calendars/${cal.id}/dates`, { holidayDate, holidayCode, nameVi: vi, nameEn: en,
        dayType: holidayCode === 'NGAY_TL' ? 'COMPANY' : 'PUBLIC', lunarMonth, lunarDay, paid: true,
        legalRef: holidayCode === 'NGAY_TL' ? 'Thỏa ước lao động tập thể 2026' : 'Điều 112 BLLĐ 2019 [verify-legal]' });
    }
    for (const le of assignTo) {
      await owner.post(`/attendance/holiday-calendars/${cal.id}/assignments`, { legalEntityId: LE[le], validFrom: '2025-07-01' });
    }
    return cal;
  }
  await step(`calendar VN_STANDARD (${VN_HOLIDAYS.length} public holidays 2026-2027) for HQ and SGN`, () =>
    calendar('VN_STANDARD', 'Lịch nghỉ lễ Việt Nam', 'Vietnam public holidays', VN_HOLIDAYS, ['HQ', 'SGN']));
  await step(`calendar MFG_FACTORY (VN holidays + company day ${MFG_COMPANY_DAY[0]}) for MFG`, () =>
    calendar('MFG_FACTORY', 'Lịch nghỉ Nhà máy Bắc Ninh', 'Bac Ninh factory calendar', [...VN_HOLIDAYS, MFG_COMPANY_DAY], ['MFG']));

  // ------------------------------------------------------------------------------------------ schedules
  section('Attendance: shifts, weekly patterns and assignment rules');
  const shiftId = {};
  const existingShifts = list(await owner.get('/attendance/shifts'));
  for (const [code, nameVi, startTime, endTime, stdHours, dayValue, breaks] of SHIFTS) {
    shiftId[code] = await step(`shift ${code} ${startTime}-${endTime}`, async () => {
      const found = existingShifts.find((s) => s.code === code);
      if (found) return found.id;
      // company rule: up to 60 min short still counts as a full day (late / early minutes are reported to Payroll);
      // without it the engine's default (the full working time) turns every late arrival into half a day absent
      const work = stdHours * 60;
      const r = await owner.post('/attendance/shifts', { code, nameVi, startTime, endTime, stdHours, dayValue,
        graceInMin: 5, graceOutMin: 5, punchWindowBeforeMin: 120, punchWindowAfterMin: 240,
        minMinutesFullDay: Math.max(work - 60, work / 2), minMinutesHalfDay: work / 2,
        breaks: breaks.map(([start, end, paid]) => ({ start, end, durationMin: minutes(end) - minutes(start), paid })) });
      return r.shift.id;
    });
  }
  const patternId = {};
  const existingPatterns = list(await owner.get('/attendance/schedule-patterns'));
  for (const [code, nameVi, week] of PATTERNS) {
    patternId[code] = await step(`pattern ${code} (${nameVi})`, async () => {
      const found = existingPatterns.find((p) => p.code === code);
      if (found) return found.id;
      const days = week.map((s, dayIndex) => (s === null ? { dayIndex, dayKind: 'REST' }
        : s === 'OFF' ? { dayIndex, dayKind: 'OFF' } : { dayIndex, dayKind: 'WORK', shiftCode: s }));
      return (await owner.post('/attendance/schedule-patterns', { code, nameVi, cycleLengthDays: 7, anchorDate: ANCHOR_MONDAY, days })).pattern.id;
    });
  }
  const existingRules = list(await owner.get('/attendance/schedule-rules'));
  // code, priority (lower first), criteria, pattern
  const RULES = [
    ['R_MFG_HAN', 10, { legalEntityId: LE.MFG, jobTitleId: ctx.job?.WELDER }, 'XUONG_CA2'],
    ['R_MFG_QC', 20, { legalEntityId: LE.MFG, orgUnitId: ctx.ou?.['MFG-QC'] }, 'BAN_TG_SANG'],
    ['R_MFG', 100, { legalEntityId: LE.MFG }, 'XUONG_CA1'],
    ['R_SGN', 100, { legalEntityId: LE.SGN }, 'SGN_T2_T7'],
    ['R_HQ', 100, { legalEntityId: LE.HQ }, 'VP_T2_T6'],
  ];
  for (const [code, priority, criteria, pattern] of RULES) {
    await step(`rule ${code} (priority ${priority}) -> ${pattern}`, async () => {
      if (existingRules.some((r) => r.code === code)) return;
      const r = await owner.post('/attendance/schedule-rules', { code, priority, ...criteria, patternId: patternId[pattern], validFrom: '2025-07-01' });
      return r.linesChanged;
    });
  }
  if (has('tung')) {
    await step(`Đặng Văn Tùng: MANUAL night-shift schedule XUONG_CA3 for ${C0.slice(0, 7)}`, async () => {
      const cur = list(await owner.get(`/attendance/employments/${E.tung.employmentId}/schedule-assignments`));
      if (cur.some((a) => a.source === 'MANUAL' && a.validFrom === C0)) return;
      const key = cur.find((a) => a.assignmentKey)?.assignmentKey ?? E.tung.assignmentKey;
      await owner.post(`/attendance/employments/${E.tung.employmentId}/schedule-assignments`, { assignmentKey: key,
        patternId: patternId.XUONG_CA3, validFrom: C0, validTo: addMonths(C0, 1) });
    });
  }

  // ------------------------------------------------------------------------------------------ devices
  section('Attendance: devices and enrolment mappings');
  const deviceByLoc = {};
  const deviceId = {};
  const existingDevices = list(await owner.get('/attendance/devices'));
  for (const [code, name, terminalCode, vendor, model, le, loc] of DEVICES) {
    deviceId[code] = await step(`device ${code} (${vendor} ${model})`, async () => {
      const found = existingDevices.find((d) => d.code === code);
      const id = found?.id ?? (await owner.post('/attendance/devices', { code, name, terminalCode, vendor, model,
        serialNo: `SN-${terminalCode}-2025`, legalEntityId: LE[le], locationId: ctx.loc?.[loc], timeZone: 'Asia/Ho_Chi_Minh',
        fileLayoutCode: 'STANDARD', status: 'ACTIVE' })).id;
      return id;
    });
    deviceByLoc[ctx.loc?.[loc]] = { code, terminalCode, id: deviceId[code] };
  }
  const enrol = {};
  const keys = Object.keys(E);
  for (const [i, k] of keys.entries()) {
    const e = E[k];
    e.device = deviceByLoc[e.locationId] ?? deviceByLoc[ctx.loc?.[e.le === 'MFG' ? 'BN-FAC' : e.le === 'SGN' ? 'HCM-HO' : 'HN-HO']];
    enrol[k] = String(1001 + i);
    await step(`enrol id ${enrol[k]} on ${e.device?.code} -> ${e.employeeNo} ${e.name}`, async () => {
      const cur = list(await owner.get('/attendance/enrolment-mappings', { employmentId: e.employmentId }));
      if (cur.length) { enrol[k] = cur[0].enrolId; return; }
      await owner.post('/attendance/enrolment-mappings', { deviceId: e.device.id, enrolId: enrol[k], employmentId: e.employmentId,
        validFrom: e.hireDate });
    });
  }

  // ------------------------------------------------------------------------------------------ workflows, ESS
  section('Attendance: approval workflows and ESS role');
  await step('workflows att.LEAVE / att.OT_REQUEST / att.ATT_CORRECTION: line manager, else HR admin of the LE', async () => {
    const defs = list(await owner.get('/core/workflow-definitions'));
    for (const [processTypeCode, code, nameVi, nameEn] of [
      ['att.LEAVE', 'ATT_LEAVE_MGR', 'Nghỉ phép: quản lý trực tiếp', 'Leave: line manager'],
      ['att.OT_REQUEST', 'ATT_OT_MGR', 'Làm thêm giờ: quản lý trực tiếp', 'Overtime: line manager'],
      ['att.ATT_CORRECTION', 'ATT_CORR_MGR', 'Điều chỉnh công: quản lý trực tiếp', 'Timesheet correction: line manager'],
    ]) {
      if (defs.some((d) => d.code === code)) continue;
      await owner.post('/core/workflow-definitions', { processTypeCode, code, nameVi, nameEn, matchPriority: 10, conditions: {},
        validFrom: '2020-01-01', onResolverFailure: 'LE_HR_ADMIN',
        steps: [{ stepKey: 'manager', nameVi: 'Quản lý trực tiếp duyệt', nameEn: 'Line manager', resolver: { type: 'LINE_MANAGER', params: {} }, allowReturn: true }] });
    }
  });
  const essRole = await step('role ESS_ATT (attendance self-service; scope SELF)', async () => {
    const found = (await owner.get('/core/roles')).find((r) => r.code === 'ESS_ATT');
    if (found) return found.id;
    return (await owner.post('/core/roles', { code: 'ESS_ATT', nameVi: 'Nhân viên tự phục vụ - Chấm công', nameEn: 'ESS - Attendance',
      permissions: ['att.ess.view', 'att.leave_request.create', 'att.leave_request.view', 'att.leave_balance.view',
        'att.timesheet_correction.request', 'att.overtime.consent', 'att.overtime.view'].map((code) => ({ code })) })).id;
  });
  for (const login of ['employee', 'employee2']) {
    if (!essRole || !ctx.users?.[login]) continue;
    await step(`grant ESS_ATT to ${USERS[login].username}`, async () => {
      const current = await owner.get(`/core/users/${ctx.users[login].id}/role-assignments`);
      if (list(current).some((a) => a.roleId === essRole)) return;
      await owner.post(`/core/users/${ctx.users[login].id}/role-assignments`, { roleId: essRole, scopeType: 'SELF', scopeIds: [],
        includeSubtree: false, validFrom: '2020-01-01' });
    });
  }

  // ------------------------------------------------------------------------------------------ payroll stand-in
  // With Payroll's own pay groups (payroll.mjs seedPayrollSetup) T&A already has its periods and assignments; the
  // stand-in would add a second pay group per employee.
  const realPayroll = Object.keys(ctx.payGroups ?? {}).length > 0;
  section(realPayroll ? 'Attendance: pay calendars and pay groups come from Payroll (payroll.mjs)' : 'Attendance: pay calendars and pay groups (dev Payroll stand-in)');
  for (const [k, pg] of realPayroll ? [] : Object.entries(PAY_GROUPS)) {
    await step(`pay calendar ${k} (${pg.method}${pg.value ? ' ' + pg.value : ''}): ${P0.slice(0, 7)} .. ${addMonths(C0, 1).slice(0, 7)}`, () =>
      owner.post('/dev/payroll/pay-calendars', { eventId: stableId(`pay-calendar:${k}:${P0}`), legalEntityId: LE[k], payGroupId: pg.id,
        stdDayMethod: pg.method, stdDayValue: pg.value,
        periods: [P0, C0, addMonths(C0, 1)].map((start) => ({ payPeriodId: stableId(`pay-period:${k}:${start}`), periodStart: start,
          periodEnd: lastOfMonth(start), otPeriodStart: start, otPeriodEnd: lastOfMonth(start), closeDeadline: addDays(lastOfMonth(start), 3) })) }));
  }
  for (const e of realPayroll ? [] : Object.values(E)) {
    await step(`pay group ${e.le} -> ${e.employeeNo} ${e.name}`, () => owner.post('/dev/payroll/pay-group-assignments', {
      eventId: stableId(`pga-event:${e.employmentId}`), assignmentId: stableId(`pga:${e.employmentId}`), employmentId: e.employmentId,
      payGroupId: PAY_GROUPS[e.le].id, legalEntityId: LE[e.le], validFrom: e.hireDate, validTo: null, sourceVersion: 1 }));
  }

  // ------------------------------------------------------------------------------------------ work plans
  section('Attendance: planned working days');
  const plan = {};
  await step(`work plans ${P0} .. ${C_END} of ${keys.length} employments`, async () => {
    for (const k of keys) {
      const days = await owner.get(`/attendance/employments/${E[k].employmentId}/work-plan`, { from: P0, to: C_END });
      plan[k] = days.filter((d) => d.scheduled && d.dayKind === 'WORK' && !d.holiday && !d.substituteForDate && d.date >= E[k].hireDate)
        .map((d) => ({ date: d.date, shift: d.shiftCode }));
    }
  });
  /** The n-th (1-based) working day of `k` on or after `from`. */
  const workDay = (k, from, n) => plan[k]?.filter((d) => d.date >= from)[n - 1]?.date;
  const shiftOn = (k, date) => plan[k]?.find((d) => d.date === date)?.shift;
  const restDays = (from, to) => { const r = []; for (let d = from; d <= to; d = addDays(d, 1)) if (dow(d) === 0) r.push(d); return r; };

  // ------------------------------------------------------------------------------------------ leave set-up
  section('Attendance: leave types, policies and balances');
  await step('statutory VN leave types (ANNUAL, SICK, MATERNITY, ...)', () => owner.post('/attendance/leave-types/statutory'));
  const types = Object.fromEntries(list(await owner.get('/attendance/leave-types')).map((t) => [t.code ?? t.data?.code, t.id]));
  const policies = list(await owner.get('/attendance/leave-policies'));
  // LE, base days, carry max, carry expiry months, expiry action
  for (const [k, base, carry, expiry, action] of [['HQ', 14, 5, 3, 'FORFEIT'], ['MFG', 12, 3, 3, 'ENCASH'], ['SGN', 12, 5, 6, 'FLAG']]) {
    await step(`policy ANNUAL_${k}: ${base} days/year + 1 per 5 years, monthly accrual, carry ${carry} for ${expiry} months then ${action}`, async () => {
      if (policies.some((p) => (p.code ?? p.data?.code) === `ANNUAL_${k}`)) return;
      await owner.post('/attendance/leave-policies', { leaveTypeId: types.ANNUAL, code: `ANNUAL_${k}`, legalEntityId: LE[k],
        accrualMethod: 'MONTHLY', baseEntitlementDays: base, seniorityStepYears: 5, seniorityStepDays: 1, prorationRule: 'ND145_HALF_MONTH',
        leaveYearStartMonth: 1, carryOverMaxDays: carry, carryOverExpiryMonths: expiry, expiryAction: action, allowNegativeDays: 0,
        noticeDays: 0, validFrom: '2025-01-01' });
    });
  }
  const months = [];
  for (let m = '2025-07-01'; m <= C0; m = addMonths(m, 1)) months.push(m.slice(0, 7));
  await step(`monthly accrual ${months[0]} .. ${months.at(-1)} (all legal entities), year end 2025, carry expiry`, async () => {
    for (const month of months) {
      if (month === '2026-01') await owner.post('/attendance/leave-balances/year-end', { year: 2025 });
      await owner.post('/attendance/leave-balances/accrual', { month });
    }
    await owner.post('/attendance/leave-balances/carry-expiry', { asOf: TODAY });
  });
  if (has('john')) {
    await step('John Smith: +2 days annual leave (expatriate contract term), HR adjustment', () =>
      owner.post(`/attendance/employments/${E.john.employmentId}/leave-adjustments`, { leaveTypeId: types.ANNUAL,
        leaveYear: Number(TODAY.slice(0, 4)), quantity: 2, reason: 'Điều khoản HĐLĐ người nước ngoài: thêm 2 ngày phép năm' }));
  }

  // ------------------------------------------------------------------------------------------ leave requests
  section('Attendance: leave requests');
  const leaveDays = {}; // key -> Set of dates without punches
  const off = (k, ...dates) => dates.filter(Boolean).forEach((d) => (leaveDays[k] ??= new Set()).add(d));
  /**
   * A supporting document for an SI leave. Core has no T&A document type for leave evidence, and T&A does not check
   * the ids it is given: a person with a special status (Hạnh, PREGNANCY) gets a real scan filed as that status's
   * evidence; anyone else gets a placeholder id, as the integration tests do.
   */
  async function evidence(k) {
    const statuses = list(await owner.get(`/people/persons/${E[k].personId}/special-statuses`).catch(() => []));
    const status = statuses.find((s) => s.statusType === 'PREGNANCY');
    if (!status) return stableId(`leave-evidence:${k}`);
    const doc = await owner.upload('/core/documents', { documentTypeCode: 'HR_SPECIAL_STATUS_EVIDENCE', ownerEntityId: status.id,
      title: 'Giấy xác nhận thai kỳ / chứng sinh' });
    await sleep(2500); // dev storage reports the scan CLEAN ~1.5 s after the upload
    return doc.id;
  }
  async function leave(label, k, body, { by = owner, outcome = 'APPROVE', attach = false } = {}) {
    if (!E[k] || !body.startDate) return;
    await step(label, async () => {
      const existing = list(await owner.get(`/attendance/employments/${E[k].employmentId}/leave-requests`, { from: body.startDate, to: body.endDate ?? body.startDate }));
      if (existing.some((r) => ['PENDING', 'APPROVED'].includes(r.status))) return;
      if (attach) body.attachmentDocumentIds = [await evidence(k)];
      const r = await by.post(`/attendance/employments/${E[k].employmentId}/leave-requests`, body);
      if (outcome) await approveAll(r, { action: outcome });
      return r.status;
    });
    if (outcome === 'APPROVE') {
      const days = (plan[k] ?? []).filter((d) => d.date >= body.startDate && d.date <= (body.endDate ?? body.startDate)).map((d) => d.date);
      if (!body.startPart || body.startPart === 'FULL') off(k, ...days);
    }
  }
  const anLeave = [workDay('an', P0, 8), workDay('an', P0, 9)];
  await leave(`Nguyễn Văn An: annual leave ${anLeave.join(', ')} (approved by manager.it)`, 'an',
    { leaveTypeCode: 'ANNUAL', startDate: anLeave[0], endDate: anLeave[1], reason: 'Về quê có việc gia đình' });
  const thuHalf = workDay('thu', P0, 12);
  await leave(`Phạm Thị Thu: half-day annual leave PM ${thuHalf} (approved)`, 'thu',
    { leaveTypeCode: 'ANNUAL', startDate: thuHalf, endDate: thuHalf, startPart: 'PM', endPart: 'PM', reason: 'Đưa con đi khám' });
  const haiSick = [workDay('hai', P0, 4), workDay('hai', P0, 6)];
  await leave(`Lý Văn Hải: SI sick leave ${haiSick.join(' .. ')} with certificate (approved)`, 'hai',
    { leaveTypeCode: 'SICK', startDate: haiSick[0], endDate: haiSick[1], reason: 'Sốt xuất huyết',
      siClaim: { certificateType: 'C65', certificateNo: `C65-BN-${P0.slice(0, 7)}-0042`, certificateDate: haiSick[0],
        issuingFacility: 'Bệnh viện Đa khoa tỉnh Bắc Ninh', diagnosisCategory: 'A91 - Sốt xuất huyết Dengue', longTermIllness: false,
        treatmentType: 'OUTPATIENT' } }, { attach: true });
  const yenWedding = [workDay('yen', P0, 15), workDay('yen', P0, 17)];
  await leave(`Trịnh Thị Yến: own marriage leave ${yenWedding.join(' .. ')} (approved by manager.sales)`, 'yen',
    { leaveTypeCode: 'MARRIAGE_SELF', startDate: yenWedding[0], endDate: yenWedding[1], reason: 'Nghỉ cưới' });
  const tungUnpaid = workDay('tung', P0, 18);
  await leave(`Đặng Văn Tùng: unpaid family leave ${tungUnpaid} (approved)`, 'tung',
    { leaveTypeCode: 'PERSONAL_UNPAID', startDate: tungUnpaid, endDate: tungUnpaid, reason: 'Việc riêng gia đình' });
  const binhDay = workDay('binh', C0, 3);
  await leave(`Hoàng Thị Bình: annual leave ${binhDay} (approved)`, 'binh',
    { leaveTypeCode: 'ANNUAL', startDate: binhDay, endDate: binhDay, reason: 'Làm thủ tục cá nhân' });
  const hungTrip = [workDay('hung', addDays(TODAY, 7), 1), workDay('hung', addDays(TODAY, 7), 3)];
  await leave(`Trần Văn Hùng: annual leave ${hungTrip.join(' .. ')} (left PENDING with hr.admin)`, 'hung',
    { leaveTypeCode: 'ANNUAL', startDate: hungTrip[0], endDate: hungTrip[1], reason: 'Du lịch cùng gia đình' }, { outcome: null });
  const kienDay = workDay('kien', addDays(TODAY, 3), 1);
  await leave(`Mai Văn Kiên: annual leave ${kienDay} (REJECTED by manager.it)`, 'kien',
    { leaveTypeCode: 'ANNUAL', startDate: kienDay, endDate: kienDay, reason: 'Việc cá nhân' }, { outcome: 'REJECT' });
  if (has('hanh')) {
    await leave('Vũ Thị Hạnh: maternity leave from 2027-01-11, 6 months (left PENDING with hr.admin)', 'hanh',
      { leaveTypeCode: 'MATERNITY', startDate: '2027-01-11', endDate: '2027-07-10', reason: 'Nghỉ sinh con',
        siClaim: { certificateType: 'GIAY_CHUNG_SINH', certificateNo: 'Dự kiến', certificateDate: TODAY,
          issuingFacility: 'Bệnh viện Phụ sản Hà Nội', childrenBornCount: 1, caesarean: false } }, { outcome: null, attach: true });
  }
  if (has('an') && ctx.users?.employee) {
    const anNext = workDay('an', addDays(TODAY, 10), 1);
    await leave(`ESS (employee): annual leave ${anNext} (PENDING with manager.it)`, 'an',
      { leaveTypeCode: 'ANNUAL', startDate: anNext, endDate: anNext, reason: 'Đi khám sức khỏe định kỳ' },
      { by: client(USERS.employee), outcome: null });
  }

  // ------------------------------------------------------------------------------------------ overtime
  section('Attendance: overtime (pre-approved, with consent)');
  const ot = {}; // key -> [{date, start, end}] approved, for the punch file
  async function overtime(label, ks, date, startTime, endTime, { approve = true, capOverrideReason, reason = 'Hoàn thành công việc gấp' } = {}) {
    ks = ks.filter((k) => E[k]);
    if (!ks.length || !date) return;
    await step(label, async () => {
      const existing = list(await owner.get(`/attendance/employments/${E[ks[0]].employmentId}/overtime-requests`, { from: date, to: date }));
      if (existing.some((r) => ['PENDING', 'APPROVED'].includes(r.status) && r.workDate === date)) return;
      const out = await owner.post('/attendance/overtime-requests', { employmentIds: ks.map((k) => E[k].employmentId), workDate: date,
        startTime, endTime, reason, consent: true, consentMethod: 'PAPER', submit: true, capOverrideReason });
      const blocked = out.filter((o) => !o.submitted);
      if (blocked.length) throw new Error(`not submitted: ${JSON.stringify(blocked.map((o) => o.findings))}`);
      if (approve) for (const o of out) await approveAll(o.request);
      return out.map((o) => o.findings?.map((f) => f.code).join(',')).filter(Boolean).join('; ') || undefined;
    });
    if (approve) ks.forEach((k) => (ot[k] ??= []).push({ date, start: startTime, end: endTime }));
  }
  for (const n of [3, 7, 11]) {
    await overtime(`Nguyễn Văn An: OT 17:30-20:30 on working day #${n} of ${P0.slice(0, 7)} (approved)`, ['an'], workDay('an', P0, n), '17:30', '20:30',
      { reason: 'Triển khai phiên bản phần mềm cho khách hàng' });
  }
  const p0Saturday = restDays(P0, P0_END).map((d) => addDays(d, -1)).find((d) => d >= P0 && !plan.duc?.some((x) => x.date === d));
  await overtime(`Phan Văn Đức: Saturday OT ${p0Saturday} 08:00-12:00 (OFF day, approved)`, ['duc'], p0Saturday, '08:00', '12:00',
    { reason: 'Kiểm thử hồi quy trước khi phát hành' });
  const p0Sunday = restDays(P0, P0_END)[1];
  // 10:00 keeps >= 12 h after Hải's Saturday CA2 (ends 22:00) and before Tùng's Monday CA1 (06:00)
  await overtime(`MFG group request: Tùng + Hải, Sunday ${p0Sunday} 10:00-18:00 (rest day, approved)`, ['tung', 'hai'], p0Sunday, '10:00', '18:00',
    { reason: 'Đơn hàng xuất khẩu gấp' });
  await overtime(`Lý Văn Hải: night OT 22:00-00:00 after CA2 on ${workDay('hai', P0, 9)} (approved)`, ['hai'], workDay('hai', P0, 9), '22:00', '00:00',
    { reason: 'Bảo trì dây chuyền hàn' });
  // Hải in the current month: Sundays + nights until the 40 h monthly cap is crossed (warning, then an override)
  if (has('hai')) {
    let used = 0;
    const slots = [
      ...restDays(C0, YESTERDAY).map((d) => [d, '10:00', '21:00']),
      ...(plan.hai ?? []).filter((d) => d.date >= C0 && d.date < YESTERDAY).slice(0, 8).map((d) => [d.date, '22:00', '01:00']),
    ];
    for (const [d, s, e] of slots) {
      const len = ((minutes(e) - minutes(s) + 1440) % 1440) / 60;
      if (used >= 44) break;
      const over = used + len > 40;
      await overtime(`Lý Văn Hải: OT ${d} ${s}-${e} (month total ${used + len} h${over ? ', above the 40 h cap: override' : ''})`, ['hai'], d, s, e,
        { reason: 'Đơn hàng xuất khẩu gấp', capOverrideReason: over ? 'Đơn hàng xuất khẩu gấp, người lao động đồng ý bằng văn bản' : undefined });
      used += len;
    }
  }
  if (has('an')) {
    const d = workDay('an', addDays(TODAY, 2), 1);
    await step(`OT ${d} 17:30-19:30 for Nguyễn Văn An: created without consent, consent in ESS, submitted (PENDING with manager.it)`, async () => {
      const existing = list(await owner.get(`/attendance/employments/${E.an.employmentId}/overtime-requests`, { from: d, to: d }));
      if (existing.some((r) => ['PENDING', 'APPROVED'].includes(r.status))) return;
      const [o] = await owner.post('/attendance/overtime-requests', { employmentIds: [E.an.employmentId], workDate: d, startTime: '17:30',
        endTime: '19:30', reason: 'Hỗ trợ khách hàng go-live' });
      if (ctx.users?.employee) await client(USERS.employee).post(`/attendance/overtime-requests/${o.request.id}/consent`);
      else await owner.post(`/attendance/overtime-requests/${o.request.id}/consent`);
      return (await owner.post(`/attendance/overtime-requests/${o.request.id}/submit`, {})).submitted;
    });
  }

  // ------------------------------------------------------------------------------------------ punches
  section('Attendance: punch file (Core import ATT_PUNCH_EXCEL)');
  // special days without punches: trips / WFH / suspension (admin-coded below), one absence, missing in / out
  const longTrip = [workDay('long', P0, 5), workDay('long', P0, 6), workDay('long', P0, 7)].filter(Boolean);
  const johnTrip = [workDay('john', P0, 13), workDay('john', P0, 14)].filter(Boolean);
  // current month: only days already past - T&A refuses edits of future days (early in the month this may be empty)
  const kienWfh = [workDay('kien', C0, 2), workDay('kien', C0, 5)].filter((d) => d && d <= YESTERDAY);
  const kienAbsent = workDay('kien', C0, 7);
  const lanSuspended = (plan.lan ?? []).filter((d) => d.date >= '2026-10-01' && d.date <= YESTERDAY).map((d) => d.date);
  off('long', ...longTrip); off('john', ...johnTrip); off('kien', ...kienWfh, kienAbsent); off('lan', ...lanSuspended);
  const miss = (k, from, n, dir) => { const d = workDay(k, from, n); return d ? { [d]: dir } : {}; };
  const missing = { // key -> {date: 'IN' | 'OUT'}
    duc: miss('duc', P0, 10, 'OUT'), // fixed by an approved correction request
    thu: miss('thu', P0, 5, 'IN'), // fixed by an admin edit
    an: miss('an', C0, 3, 'OUT'), // ESS correction left pending
    quan: miss('quan', C0, 4, 'OUT'), // left open: exception in the current month
  };
  const rows = [['terminal', 'enrol_id', 'punch_date', 'punch_time', 'direction', 'verify_method']];
  const punch = (k, date, min, dir) => rows.push([E[k].device.terminalCode, enrol[k], min >= 1440 ? addDays(date, 1) : date, hm(min), dir,
    rnd(k, date, dir, 'v') < 0.8 ? 'Khuôn mặt' : 'Vân tay']);
  for (const k of keys) {
    if (!E[k].device) continue;
    const otOf = (d) => (ot[k] ?? []).filter((o) => o.date === d);
    const days = new Set([...(plan[k] ?? []).map((d) => d.date), ...(ot[k] ?? []).map((o) => o.date)]);
    for (const date of [...days].sort()) {
      if (date < P0 || date > YESTERDAY || leaveDays[k]?.has(date)) continue;
      const code = shiftOn(k, date);
      let inMin, outMin;
      if (code) {
        const s = minutes(SHIFT[code].start);
        let e = minutes(SHIFT[code].end);
        if (e <= s) e += 1440;
        const late = rnd(k, date, 'late') < 0.06;
        inMin = s - (late ? -Math.round(8 + rnd(k, date, 'l') * 20) : Math.round(3 + rnd(k, date, 'i') * 22));
        outMin = e + Math.round(2 + rnd(k, date, 'o') * 20);
        if (rnd(k, date, 'early') < 0.03) outMin = e - Math.round(10 + rnd(k, date, 'e') * 25);
      }
      for (const o of otOf(date)) { // overtime: stay until it ends (or come in for it on a day off)
        const os = minutes(o.start);
        let oe = minutes(o.end);
        if (oe <= os) oe += 1440;
        if (inMin === undefined) { inMin = os - Math.round(5 + rnd(k, date, 'oi') * 10); outMin = oe + Math.round(2 + rnd(k, date, 'oo') * 8); }
        else if (os >= outMin - 60) outMin = Math.max(outMin, oe + Math.round(2 + rnd(k, date, 'oo') * 8));
        else if (oe <= inMin + 60) inMin = Math.min(inMin, os - 5);
      }
      if (inMin === undefined) continue;
      if (missing[k]?.[date] !== 'IN') punch(k, date, inMin, 'IN');
      if (missing[k]?.[date] !== 'OUT') punch(k, date, outMin, 'OUT');
    }
  }
  // an enrol id nobody is mapped to: a seasonal worker's temporary card -> quarantine
  if (E.tung) for (const n of [2, 3, 4]) {
    const d = workDay('tung', P0, n);
    if (d) rows.push(['BNF01', '9999', d, '05:52', 'IN', 'Thẻ'], ['BNF01', '9999', d, '14:07', 'OUT', 'Thẻ']);
  }
  const csv = rows.map((r) => r.map((c) => (/[",;\n]/.test(c) ? `"${c.replaceAll('"', '""')}"` : c)).join(',')).join('\r\n') + '\r\n';
  const job = await step(`import ${rows.length - 1} punches ${P0} .. ${YESTERDAY} (validate, then commit)`, async () => {
    const sha = createHash('sha256').update(csv).digest('hex');
    const done = list(await owner.get('/core/imports/jobs', { importType: 'ATT_PUNCH_EXCEL', status: 'COMMITTED' }));
    if (done.some((j) => j.fileSha256 === sha)) return 'already imported';
    const up = await owner.upload('/core/imports/jobs', { importType: 'ATT_PUNCH_EXCEL' },
      { name: `cham-cong-mau-${P0.slice(0, 7)}-${YESTERDAY}.csv`, blob: new Blob([csv], { type: 'text/csv' }) });
    const wait = async (ok) => {
      for (let i = 0; i < 180; i++) {
        const j = await owner.get(`/core/imports/jobs/${up.id}`);
        if (ok.includes(j.status)) return j;
        if (['FAILED', 'ERROR', 'CANCELLED'].includes(j.status)) throw new Error(`import ${j.status}: ${JSON.stringify(j).slice(0, 400)}`);
        await sleep(1000);
      }
      throw new Error('import timed out');
    };
    const v = await wait(['VALIDATED']);
    await owner.post(`/core/imports/jobs/${up.id}/commit`);
    const c = await wait(['COMMITTED']);
    return `${c.status}, ${v.errorCount ?? 0} row errors, ${v.warningCount ?? '?'} warnings`;
  });

  // ------------------------------------------------------------------------------------------ timesheets
  section('Attendance: daily timesheets, admin edits and corrections');
  await step(`recompute timesheets ${P0} .. ${YESTERDAY} (all legal entities)`, async () => {
    for (const le of Object.values(LE)) await owner.post('/attendance/timesheets/recompute', { legalEntityId: le, from: P0, to: YESTERDAY });
  });
  async function edit(label, items, body) {
    if (!items.length) return;
    await step(label, () => owner.post('/attendance/timesheets/edits', { days: items, ...body }));
  }
  const days = (k, dates) => (E[k] ? dates.filter(Boolean).map((workDate) => ({ employmentId: E[k].employmentId, workDate })) : []);
  await edit(`Bùi Văn Long: business trip CT ${longTrip.join(', ')}`, days('long', longTrip),
    { code: 'CT', reason: 'Công tác Hà Nội: họp kế hoạch kinh doanh quý IV' });
  await edit(`John Smith: overseas trip CTNN ${johnTrip.join(', ')}`, days('john', johnTrip),
    { code: 'CTNN', reason: 'Công tác Singapore: hội thảo kỹ thuật khu vực' });
  await edit(`Mai Văn Kiên: work from home WFH ${kienWfh.join(', ')}`, days('kien', kienWfh),
    { code: 'WFH', reason: 'Làm việc tại nhà theo đề xuất của quản lý' });
  if (lanSuspended.length) {
    await step(`Ngô Thị Lan: ${lanSuspended.length} days coded TH (contract suspended from 2026-10-01; People does not feed suspensions yet)`, async () => {
      try {
        return await owner.post('/attendance/timesheets/edits', { days: days('lan', lanSuspended), code: 'TH', reason: 'Tạm hoãn HĐLĐ theo thỏa thuận từ 01/10/2026' });
      } catch (e) {
        if (!(e instanceof ApiError)) throw e;
        return owner.post('/attendance/timesheets/edits', { days: days('lan', lanSuspended), code: 'KL', reason: 'Tạm hoãn HĐLĐ theo thỏa thuận từ 01/10/2026' });
      }
    });
  }
  const thuDay = Object.keys(missing.thu)[0];
  if (has('thu') && thuDay) {
    await edit(`Phạm Thị Thu: missing check-in on ${thuDay} set by HR (08:00-17:05)`, days('thu', [thuDay]),
      { inAt: instant(thuDay, '08:00'), outAt: instant(thuDay, '17:05'), reason: 'Quên chấm công vào, đã xác nhận với quản lý' });
  }
  async function correction(label, k, date, by, approve) {
    if (!E[k] || !date) return;
    await step(label, async () => {
      const r = await by.post(`/attendance/employments/${E[k].employmentId}/timesheet-corrections`, { workDate: date,
        correctionType: 'MISSING_PUNCH', requestedOut: instant(date, '17:10'), reasonText: 'Quên chấm công ra' });
      if (approve) await approveAll(r);
      return r.status;
    });
  }
  await correction(`Phan Văn Đức: missing check-out ${Object.keys(missing.duc)[0]}, correction request (approved by manager.it)`, 'duc',
    Object.keys(missing.duc)[0], owner, true);
  if (ctx.users?.employee) {
    await correction(`ESS (employee): missing check-out ${Object.keys(missing.an)[0]}, correction request (PENDING with manager.it)`, 'an',
      Object.keys(missing.an)[0], client(USERS.employee), false);
  }
  await step(`recompute ${P0} .. ${YESTERDAY} after edits and corrections`, async () => {
    await sleep(1500);
    for (const le of Object.values(LE)) await owner.post('/attendance/timesheets/recompute', { legalEntityId: le, from: P0, to: YESTERDAY });
  });
  await step('quarantine: unmapped enrol id 9999 on BNF01 (left for the admin to resolve)', async () => {
    const q = await owner.get('/attendance/punches/quarantine/counts', { from: P0, to: YESTERDAY });
    return JSON.stringify(q);
  });

  // ------------------------------------------------------------------------------------------ periods
  // With real Payroll every period is only closed here: payroll.mjs then submits the MFG run (hold) and approves the
  // HQ run (lock). The stand-in fakes both with dev endpoints.
  section(realPayroll
    ? `Attendance: close ${P0.slice(0, 7)} for every pay group (Payroll's runs hold / lock them); ${C0.slice(0, 7)} stays open`
    : `Attendance: close ${P0.slice(0, 7)} (HQ locked by Payroll, MFG held, SGN closed); ${C0.slice(0, 7)} stays open`);
  const stages = realPayroll ? [['HQ', 'CLOSED'], ['MFG', 'CLOSED'], ['SGN', 'CLOSED']] : [['HQ', 'LOCKED'], ['MFG', 'HELD'], ['SGN', 'CLOSED']];
  for (const [k, stage] of stages) {
    await step(`${k} ${P0.slice(0, 7)}: review, close${stage !== 'CLOSED' ? ', Payroll hold' : ''}${stage === 'LOCKED' ? ', run APPROVED' : ''}`, async () => {
      const period = list(await owner.get('/attendance/attendance-periods', { legalEntityId: LE[k], from: P0, to: P0_END }))
        .find((p) => p.periodStart === P0 && (!realPayroll || p.payGroupId === ctx.payGroups[k]?.id));
      if (!period) throw new Error('no period: the pay calendar was not delivered');
      if (period.status === stage || (stage === 'HELD' && period.activeHold) || (stage === 'CLOSED' && period.status === 'LOCKED')) return period.status;
      if (period.status === 'OPEN') await owner.post(`/attendance/attendance-periods/${period.id}/review`);
      let result;
      if (!['CLOSED', 'LOCKED'].includes(period.status)) {
        const cl = await owner.get(`/attendance/attendance-periods/${period.id}/checklist`);
        const waive = cl.items.filter((i) => i.count > 0 && i.waivable).map((i) => i.code);
        result = await owner.post(`/attendance/attendance-periods/${period.id}/close`, waive.length
          ? { waive, waiveReason: 'Đã rà soát với trưởng bộ phận (dữ liệu mẫu)' } : {});
      }
      if (stage === 'CLOSED') return `v${result?.version}`;
      const version = result?.version ?? (await owner.get(`/attendance/attendance-periods/${period.id}`)).currentVersion;
      const runId = stableId(`payroll-run:${k}:${P0}`);
      const hold = await owner.post('/dev/payroll/holds', { periodId: period.id, resultVersion: version, payrollRunId: runId });
      if (!hold.granted) throw new Error(`hold refused: ${hold.refusalCode} ${hold.message}`);
      if (stage === 'LOCKED') {
        await owner.post('/dev/payroll/run-status', { eventId: stableId(`payroll-run-approved:${k}:${P0}`), payrollRunId: runId, status: 'APPROVED',
          heldVersions: [{ periodId: period.id, resultVersion: version, employmentId: null }] });
      }
      return `v${version}`;
    });
  }
  if (job === undefined) console.log('\n  (punch import failed: timesheets and the close above have no punch data)');
}
