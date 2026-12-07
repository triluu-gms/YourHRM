import { describe, expect, it } from 'vitest';
import { legalValueLines, unitOf, unwrapLegalValue } from './legalValueFormat';

const above = (from: string) => `Trên ${from}`;
const norm = (xs: string[]) => xs.map((x) => x.replace(/\s/g, ' '));

describe('legal value display (FE-BUG-016)', () => {
  it('unwraps the { value, overridden } wrapper', () => {
    expect(unwrapLegalValue({ value: { I: '4960000' }, overridden: true })).toEqual({ value: { I: '4960000' }, overridden: true });
    expect(unwrapLegalValue(730000)).toEqual({ value: 730000, overridden: false });
  });

  it('shows a map of money values per entry, numeric strings included', () => {
    const v = unwrapLegalValue({ value: { I: '4960000', II: 4410000 }, overridden: false }).value;
    expect(legalValueLines('salary.min_wage.monthly_by_region', v, above)).toEqual(['I: 4.960.000', 'II: 4.410.000']);
  });

  it('shows rates as percentages with decimals', () => {
    expect(norm(legalValueLines('INSURANCE.EE_RATE', { SI: 8, HI: 1.5, UI: 1 }, above))).toEqual(['SI: 8 %', 'HI: 1,5 %', 'UI: 1 %']);
    expect(unitOf('salary.probation.min_pct')).toBe('percent');
  });

  it('shows the PIT brackets one per line, the open-ended one as "above"', () => {
    const brackets = [
      { upTo: 10000000, rate: 5 },
      { upTo: 30000000, rate: 10 },
      { upTo: null, rate: 35 },
    ];
    expect(norm(legalValueLines('PIT.BRACKETS', brackets, above))).toEqual(['≤ 10.000.000: 5 %', '≤ 30.000.000: 10 %', 'Trên 30.000.000: 35 %']);
  });

  it('keeps counts and multipliers as plain numbers and money keys as VND', () => {
    expect(legalValueLines('INSURANCE.EXEMPT_NONWORK_DAYS', 14, above)).toEqual(['14']);
    expect(legalValueLines('INSURANCE.CAP_MULTIPLIER', { SI: 20 }, above)).toEqual(['SI: 20']);
    expect(legalValueLines('PIT.DEDUCTION.SELF', 15500000, above)).toEqual(['15.500.000']);
    expect(legalValueLines('VSS.FORM_VERSION', { D02_LT: 'QD-595' }, above)).toEqual(['D02_LT: QD-595']);
  });
});
