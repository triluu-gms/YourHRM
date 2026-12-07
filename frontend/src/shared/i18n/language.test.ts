import { afterEach, describe, expect, it } from 'vitest';
import { LANGUAGE_STORAGE_KEY, rememberLanguage, storedLanguage, toLocale } from './index';

describe('language choice on this browser (FE-BUG-017)', () => {
  afterEach(() => localStorage.removeItem(LANGUAGE_STORAGE_KEY));

  it('remembers and forgets the picked language', () => {
    expect(storedLanguage()).toBeNull();
    rememberLanguage('en');
    expect(storedLanguage()).toBe('en');
    rememberLanguage(null);
    expect(storedLanguage()).toBeNull();
  });

  it('ignores junk and maps to account locales', () => {
    localStorage.setItem(LANGUAGE_STORAGE_KEY, 'fr');
    expect(storedLanguage()).toBeNull();
    expect(toLocale('en')).toBe('en-US');
    expect(toLocale('vi')).toBe('vi-VN');
  });
});
