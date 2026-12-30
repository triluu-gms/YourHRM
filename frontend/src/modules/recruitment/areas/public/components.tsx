import { useEffect, type ReactNode } from 'react';
import { Button, Checkbox, Input, InputNumber, Layout, Radio, Select, Space, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { changeLanguage, toUiLanguage } from '@/shared/i18n';
import { PublicApiError, type PublicQuestion } from './api';
import { PUBLIC_NS } from './i18n';

export const isEn = (lang: string) => lang.startsWith('en');

/** Mobile-first public page frame (NFR-REC-002): one column, max 960 px, a vi/en switch, landmarks for screen readers. */
export function PublicFrame({ title, children }: { title: string; children: ReactNode }) {
  const { t, i18n } = useTranslation(PUBLIC_NS);
  useEffect(() => {
    document.title = title;
    document.documentElement.lang = toUiLanguage(i18n.language);
  }, [title, i18n.language]);
  return (
    <Layout style={{ minHeight: '100vh', background: '#fff' }}>
      <header style={{ maxWidth: 960, width: '100%', margin: '0 auto', padding: '12px 16px', display: 'flex', justifyContent: 'flex-end' }}>
        <Button type="link" lang={isEn(i18n.language) ? 'vi' : 'en'} onClick={() => void changeLanguage(isEn(i18n.language) ? 'vi' : 'en')}>
          {t('lang.switch')}
        </Button>
      </header>
      <main style={{ maxWidth: 960, width: '100%', margin: '0 auto', padding: '0 16px 32px' }}>{children}</main>
    </Layout>
  );
}

/** The message of a failed public call, in the page language. */
export function useErrorText() {
  const { t } = useTranslation(PUBLIC_NS);
  return (e: unknown) => {
    const code = e instanceof PublicApiError ? (e.status === 404 ? 'not-found' : e.code) : 'generic';
    return t(`errors.${code}`, { defaultValue: t('errors.generic') });
  };
}

/** A screening answer input by question type (`ScreeningRules`: YES_NO, CHOICE, NUMBER, TEXT). */
export function AnswerInput({
  question,
  id,
  value,
  onChange,
}: {
  question: PublicQuestion;
  id?: string;
  value?: unknown;
  onChange?: (v: unknown) => void;
}) {
  const { t } = useTranslation(PUBLIC_NS);
  switch (question.type) {
    case 'YES_NO':
      return (
        <Radio.Group id={id} value={value} onChange={(e) => onChange?.(e.target.value)}>
          <Radio value={true}>{t('apply.yes')}</Radio>
          <Radio value={false}>{t('apply.no')}</Radio>
        </Radio.Group>
      );
    case 'CHOICE':
      return (
        <Select
          id={id}
          value={value as string | undefined}
          onChange={(v) => onChange?.(v)}
          options={(question.options ?? []).map((o) => ({ value: o, label: o }))}
          allowClear
        />
      );
    case 'NUMBER':
      return <InputNumber id={id} value={value as number | undefined} onChange={(v) => onChange?.(v)} style={{ width: '100%' }} />;
    default:
      return <Input.TextArea id={id} autoSize value={value as string | undefined} onChange={(e) => onChange?.(e.target.value)} />;
  }
}

/**
 * The CAPTCHA provider of the apply form (REC-P2C-03): `VITE_REC_CAPTCHA_PROVIDER`, empty = none. With none the form
 * shows no CAPTCHA and sends no token (the backend's default adapter `none` asks for none).
 */
export function captchaProvider(): string {
  return String(import.meta.env.VITE_REC_CAPTCHA_PROVIDER ?? '').trim();
}

/**
 * CAPTCHA port of the apply form (NFR-REC-003), shown only when a provider is configured. No provider is chosen yet
 * (REC-P2C-03): `VITE_REC_CAPTCHA_PROVIDER=stub` (dev/test) shows the stand-in checkbox, which yields a token the
 * backend's stub verifier accepts. A real provider widget replaces this component and calls `onToken` the same way.
 */
export function CaptchaField({ onToken }: { onToken: (token: string | null) => void }) {
  const { t } = useTranslation(PUBLIC_NS);
  return (
    <Checkbox onChange={(e) => onToken(e.target.checked ? `stub-${Date.now().toString(36)}` : null)}>{t('apply.captcha')}</Checkbox>
  );
}

/** A long notice text, collapsed behind a link (keeps the form short on a phone). */
export function NoticeText({ title, body }: { title?: string | null; body?: string | null }) {
  const { t } = useTranslation(PUBLIC_NS);
  if (!body) return null;
  return (
    <details style={{ marginBottom: 8 }}>
      <summary style={{ cursor: 'pointer' }}>{t('apply.readNotice')}</summary>
      <Space direction="vertical" style={{ padding: '8px 0' }}>
        {title ? <Typography.Text strong>{title}</Typography.Text> : null}
        <Typography.Paragraph style={{ whiteSpace: 'pre-wrap', margin: 0 }}>{body}</Typography.Paragraph>
      </Space>
    </details>
  );
}
