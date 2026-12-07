import { describe, expect, it } from 'vitest';
import { enUS, unwrapLocale, viVN } from './antdLocale';

describe('antd locale (FE-BUG-012)', () => {
  it('is the real Vietnamese locale object with Form and DatePicker texts', () => {
    expect(viVN.locale).toBe('vi');
    expect(viVN.Form?.optional).toBe('(Tùy chọn)');
    expect(viVN.DatePicker?.lang).toBeDefined();
    expect(enUS.locale).toBe('en');
  });

  it('unwraps a CJS-interop double default', () => {
    expect(unwrapLocale({ default: { default: viVN } })).toBe(viVN);
    expect(unwrapLocale(viVN)).toBe(viVN);
  });
});
