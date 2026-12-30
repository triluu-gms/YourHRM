import type { ApproverResolver, ApproverResolverType, StepTemplate, StepType } from './api';

/**
 * Pure helpers of the no-code designer (BR-CORE-051/053/057). `validateDesign` mirrors the server's
 * `WorkflowDefinitionService.validate` so the admin sees mistakes before saving; the server stays the authority.
 */

/** Resolver params each resolver type needs (`WorkflowDefinitionService.validate`). */
export const RESOLVER_PARAMS: Partial<Record<ApproverResolverType, string[]>> = {
  MANAGER_N_UP: ['levels'],
  ORG_UNIT_MANAGER: ['orgUnitId'],
  ROLE_IN_SCOPE: ['roleCode'],
  USER: ['userId'],
  REQUEST_FIELD: ['field'],
  POSITION_HOLDER: ['positionId'],
};

/** Resolver types an admin can pick (POSITION_HOLDER finds nobody until People reports position holders). */
export const DESIGNER_RESOLVERS: ApproverResolverType[] = [
  'LINE_MANAGER',
  'MANAGER_N_UP',
  'ORG_UNIT_MANAGER',
  'ROLE_IN_SCOPE',
  'USER',
  'REQUESTER_PICK',
  'REQUEST_FIELD',
  'POSITION_HOLDER',
];

/** Request attributes every process type has (`StepCondition.BUILT_IN`). */
export const BUILT_IN_FIELDS = ['legalEntityId', 'orgUnitId', 'locationId', 'employeeCategoryId', 'gradeId'];

export const MAX_SLA_HOURS = 2000;
export const MAX_REMINDERS = 5;

export function emptyResolver(type: ApproverResolverType = 'LINE_MANAGER'): ApproverResolver {
  return { type, params: {} };
}

/** A new step with a key unique among `taken`. */
export function newStep(taken: string[], stepType: StepType = 'SINGLE'): StepTemplate {
  let n = taken.length + 1;
  while (taken.includes(`step${n}`)) n++;
  const key = `step${n}`;
  if (stepType === 'PARALLEL') {
    return {
      stepKey: key,
      nameVi: '',
      resolver: null,
      allowReturn: false,
      stepType,
      branches: [
        { branchKey: `${key}a`, nameVi: 'Nhánh A', steps: [{ ...newStep([...taken, key]), stepKey: `${key}a1` }] },
        { branchKey: `${key}b`, nameVi: 'Nhánh B', steps: [{ ...newStep([...taken, key]), stepKey: `${key}b1` }] },
      ],
    };
  }
  return { stepKey: key, nameVi: '', resolver: emptyResolver(), allowReturn: true, stepType };
}

/** Every step key of the design, branch steps included (`branch:<key>` for branch keys). */
export function allKeys(steps: StepTemplate[]): string[] {
  const keys: string[] = [];
  for (const s of steps) {
    keys.push(s.stepKey);
    for (const b of s.branches ?? []) {
      keys.push(`branch:${b.branchKey}`);
      for (const bs of b.steps) keys.push(bs.stepKey);
    }
  }
  return keys;
}

/** A problem found in the design: an i18n key under `designer.error.*` plus its values and where it is. */
export interface DesignError {
  path: string;
  code: string;
  values?: Record<string, string | number>;
}

export interface DesignContext {
  conditionFields: string[];
  allowsAutoApprove: boolean;
}

const KEY_PATTERN = /^[A-Za-z0-9_.-]{1,64}$/;
/** `ProcessTypeDefinition.PERMISSION`: a permission code such as `pay.run.approve`. */
export const PERMISSION_PATTERN = /^[a-z]+(\.[a-z0-9_]+)+$/;

/** Step types whose approval exercises a permission (FYI only informs; PARALLEL is the join of its branches). */
export function hasApprovalPermission(s: StepTemplate): boolean {
  const type = s.stepType ?? 'SINGLE';
  return type !== 'FYI' && type !== 'PARALLEL';
}

/** CORE-P2-31: the permission a step's approval exercises: its own, else the process type's (null = no SoD check). */
export function effectivePermission(s: StepTemplate, processTypePermission?: string | null): string | null {
  if (!hasApprovalPermission(s)) return null;
  return s.permission?.trim() || processTypePermission || null;
}

/** Client-side check of a whole design; empty = nothing found. */
export function validateDesign(steps: StepTemplate[], ctx: DesignContext): DesignError[] {
  const errors: DesignError[] = [];
  if (steps.length === 0) errors.push({ path: 'steps', code: 'noSteps' });
  const seen = new Set<string>();
  for (const k of allKeys(steps)) {
    if (seen.has(k)) errors.push({ path: k, code: 'duplicateKey', values: { key: k.replace(/^branch:/, '') } });
    seen.add(k);
  }
  steps.forEach((s, i) => checkStep(s, `${i + 1}`, ctx, errors, false));
  return errors;
}

function checkStep(s: StepTemplate, path: string, ctx: DesignContext, errors: DesignError[], inBranch: boolean) {
  const type = s.stepType ?? 'SINGLE';
  if (!KEY_PATTERN.test(s.stepKey)) errors.push({ path, code: 'badKey', values: { step: path } });
  if (!s.nameVi.trim()) errors.push({ path, code: 'nameRequired', values: { step: path } });
  if (type === 'PARALLEL') {
    if (inBranch) errors.push({ path, code: 'nestedParallel', values: { step: path } });
    const branches = s.branches ?? [];
    if (branches.length < 2) errors.push({ path, code: 'fewBranches', values: { step: path } });
    if (s.slaHours != null) errors.push({ path, code: 'parallelSla', values: { step: path } });
    branches.forEach((b, bi) => {
      if (!KEY_PATTERN.test(b.branchKey)) errors.push({ path, code: 'badKey', values: { step: `${path}.${bi + 1}` } });
      if (b.steps.length === 0) errors.push({ path, code: 'emptyBranch', values: { step: path, branch: b.branchKey } });
      b.steps.forEach((bs, j) => checkStep(bs, `${path}.${b.branchKey}${j + 1}`, ctx, errors, true));
    });
  } else {
    for (const r of [s.resolver, ...(s.extraResolvers ?? [])]) {
      if (!r) {
        errors.push({ path, code: 'resolverRequired', values: { step: path } });
        continue;
      }
      for (const p of RESOLVER_PARAMS[r.type] ?? []) {
        if (!r.params?.[p]?.trim()) errors.push({ path, code: 'paramRequired', values: { step: path, param: p } });
      }
      if (r.type === 'MANAGER_N_UP' && r.params?.levels && !(Number(r.params.levels) > 0)) {
        errors.push({ path, code: 'levelsPositive', values: { step: path } });
      }
    }
  }
  if (s.permission?.trim() && hasApprovalPermission(s) && !PERMISSION_PATTERN.test(s.permission.trim())) {
    errors.push({ path, code: 'badPermission', values: { step: path } });
  }
  for (const c of s.skipIf ?? []) {
    if (!BUILT_IN_FIELDS.includes(c.field) && !ctx.conditionFields.includes(c.field)) {
      errors.push({ path, code: 'unknownField', values: { step: path, field: c.field } });
    }
    if (c.op !== 'EMPTY' && c.op !== 'NOT_EMPTY' && c.values.length === 0) {
      errors.push({ path, code: 'conditionValue', values: { step: path, field: c.field } });
    }
  }
  if (s.slaHours != null) {
    if (type === 'FYI') errors.push({ path, code: 'fyiSla', values: { step: path } });
    if (!(s.slaHours >= 1 && s.slaHours <= MAX_SLA_HOURS)) {
      errors.push({ path, code: 'slaRange', values: { step: path, max: MAX_SLA_HOURS } });
    }
  }
  const reminders = s.reminderHours ?? [];
  if (reminders.length > 0) {
    if (s.slaHours == null) errors.push({ path, code: 'remindersNeedSla', values: { step: path } });
    if (reminders.length > MAX_REMINDERS) errors.push({ path, code: 'tooManyReminders', values: { step: path, max: MAX_REMINDERS } });
    const ascending = reminders.every((h, i) => h > 0 && (i === 0 || h > reminders[i - 1]!));
    if (!ascending || (s.slaHours != null && reminders[reminders.length - 1]! >= s.slaHours)) {
      errors.push({ path, code: 'remindersOrder', values: { step: path } });
    }
  }
  if (s.onBreach && s.onBreach !== 'NONE' && s.slaHours == null) {
    errors.push({ path, code: 'breachNeedsSla', values: { step: path } });
  }
  if (s.onBreach === 'AUTO_APPROVE' && !ctx.allowsAutoApprove) {
    errors.push({ path, code: 'autoApproveNotAllowed', values: { step: path } });
  }
}

/** Drops empty optional parts so the stored JSON stays as small as the P1 one. */
export function cleanStep(s: StepTemplate): StepTemplate {
  const type = s.stepType ?? 'SINGLE';
  const out: StepTemplate = {
    stepKey: s.stepKey.trim(),
    nameVi: s.nameVi.trim(),
    nameEn: s.nameEn?.trim() || null,
    resolver: type === 'PARALLEL' ? null : s.resolver,
    allowReturn: type === 'FYI' || type === 'PARALLEL' ? false : s.allowReturn,
    stepType: type,
  };
  if (type !== 'PARALLEL' && s.extraResolvers?.length) out.extraResolvers = s.extraResolvers;
  if (s.skipIf?.length) out.skipIf = s.skipIf;
  if (hasApprovalPermission(s) && s.permission?.trim()) out.permission = s.permission.trim();
  if (type === 'PARALLEL') {
    out.branches = (s.branches ?? []).map((b) => ({
      branchKey: b.branchKey.trim(),
      nameVi: b.nameVi.trim(),
      nameEn: b.nameEn?.trim() || null,
      steps: b.steps.map(cleanStep),
    }));
  }
  if (s.slaHours != null && type !== 'PARALLEL' && type !== 'FYI') {
    out.slaHours = s.slaHours;
    if (s.reminderHours?.length) out.reminderHours = s.reminderHours;
    if (s.onBreach && s.onBreach !== 'NONE') out.onBreach = s.onBreach;
  }
  return out;
}

/** Parses "4, 8 ,16" into [4, 8, 16]; ignores blanks, keeps invalid numbers as NaN for the validator. */
export function parseHours(raw: string): number[] {
  return raw
    .split(',')
    .map((x) => x.trim())
    .filter(Boolean)
    .map(Number);
}
