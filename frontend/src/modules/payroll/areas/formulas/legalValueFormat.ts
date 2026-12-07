import { formatMoney, formatNumber, formatPercent } from '@/shared/format';

/**
 * Display of a Legal Parameter Service value (FE-BUG-016). The preview may return a value as is or wrapped as
 * `{ value, overridden }`; numbers may come as JSON numbers or numeric strings. The unit is not in the payload, so it
 * follows the naming of the legal pack keys: `*RATE*` / `*PCT*` are percentages (8 = 8 %), money keys (wages,
 * deductions, reference level, thresholds, exempt caps) are VND, anything else a plain number.
 */
export type LegalUnit = 'percent' | 'money' | 'number';

export interface Unwrapped {
  value: unknown;
  overridden: boolean;
}

export function unwrapLegalValue(raw: unknown): Unwrapped {
  if (raw !== null && typeof raw === 'object' && !Array.isArray(raw) && 'value' in raw) {
    const o = raw as { value: unknown; overridden?: unknown };
    return { value: o.value, overridden: o.overridden === true };
  }
  return { value: raw, overridden: false };
}

const PERCENT = /(^|[._])(RATE|PCT)([._]|$)|_RATE$|_PCT$|MULTIPLIER_PCT|PREMIUM_PCT/i;
const NOT_MONEY = /(DAYS|MONTHS|YEARS|MULTIPLIER|COUNT|HOURS|MAX_CONSECUTIVE|MONTH)$/i;
const MONEY = /(WAGE|DEDUCTION|LEVEL|THRESHOLD|MEAL|UNIFORM|AMOUNT|SALARY|CAP|BASE|INCOME|ALLOWANCE)/i;

/** Unit of a key (or of a field inside an object value, e.g. `rate`, `upTo`). */
export function unitOf(key: string): LegalUnit {
  if (PERCENT.test(key) || /^rate$/i.test(key)) return 'percent';
  if (NOT_MONEY.test(key)) return 'number';
  if (MONEY.test(key) || /^(upTo|from|to|min|max)$/i.test(key)) return 'money';
  return 'number';
}

function asNumber(v: unknown): number | null {
  if (typeof v === 'number') return Number.isFinite(v) ? v : null;
  if (typeof v === 'string' && v.trim() !== '' && !Number.isNaN(Number(v))) return Number(v);
  return null;
}

/** A scalar in the unit; strings that are not numbers and booleans are shown as they are. */
export function formatScalar(v: unknown, unit: LegalUnit): string {
  if (v === null || v === undefined) return '';
  const n = asNumber(v);
  if (n === null) return String(v);
  if (unit === 'percent') return formatPercent(n);
  if (unit === 'money') return formatMoney(n);
  return formatNumber(n);
}

/**
 * The value as display lines: a scalar is one line; a map (e.g. min wage by region I..IV) is one `key: value` line
 * per entry in the parent key's unit; a list of objects (e.g. the PIT brackets) is one line per item, a bracket as
 * "≤ upTo: rate" (the open-ended last one as "> previous upTo"); a list of scalars is joined.
 */
export function legalValueLines(key: string, value: unknown, aboveLabel: (from: string) => string): string[] {
  const unit = unitOf(key);
  if (value === null || value === undefined) return [];
  if (Array.isArray(value)) {
    if (value.every((x) => x !== null && typeof x === 'object' && !Array.isArray(x))) {
      const items = value as Record<string, unknown>[];
      if (items.every((x) => 'rate' in x && 'upTo' in x)) {
        return items.map((x, i) => {
          const rate = formatScalar(x.rate, 'percent');
          if (x.upTo === null || x.upTo === undefined) {
            const prev = i > 0 ? formatScalar(items[i - 1]?.upTo, 'money') : '0';
            return `${aboveLabel(prev)}: ${rate}`;
          }
          return `≤ ${formatScalar(x.upTo, 'money')}: ${rate}`;
        });
      }
      return items.map((x) => Object.entries(x).map(([k, v]) => `${k}: ${formatScalar(v, unitOf(k))}`).join(', '));
    }
    return [value.map((x) => formatScalar(x, unit)).join('; ')];
  }
  if (typeof value === 'object') {
    return Object.entries(value as Record<string, unknown>).map(([k, v]) =>
      v !== null && typeof v === 'object' ? `${k}: ${JSON.stringify(v)}` : `${k}: ${formatScalar(v, unit)}`,
    );
  }
  return [formatScalar(value, unit)];
}
