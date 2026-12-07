import { describe, expect, it } from 'vitest';
import { formatPercent, formatRate, isPercentRate } from './format';

// Intl in vi-VN may use a no-break or narrow no-break space before "%"; compare with plain spaces.
const plain = (s: string) => s.replace(/[\u00a0\u202f]/g, ' ');

describe('pay line rate formatting (FE-BUG-004)', () => {
  it('keeps the decimals of insurance percentages', () => {
    expect(plain(formatRate({ quantity: 45000000, rate: 1.5, amount: 675000 }))).toBe('1,5 %');
    expect(plain(formatRate({ quantity: 14000000, rate: 0.5, amount: 70000 }))).toBe('0,5 %');
    expect(plain(formatRate({ quantity: 40000000, rate: 8, amount: 3200000 }))).toBe('8 %');
  });

  it('treats contribution kinds as percentages even without amounts', () => {
    expect(isPercentRate({ kind: 'EMPLOYER_CONTRIBUTION', rate: 0.5 })).toBe(true);
    expect(plain(formatPercent(0.5))).toBe('0,5 %');
  });

  it('shows unit prices as money', () => {
    const daily = { quantity: 4, rate: 1956521.73913, amount: 7826087 };
    expect(isPercentRate(daily)).toBe(false);
    expect(plain(formatRate(daily))).toBe('1.956.522');
    expect(formatRate({ quantity: 1, rate: null, amount: 5 })).toBe('');
  });
});
