import { useState } from 'react';
import { Alert, Button, Card, Checkbox, Form, Input, Result, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { ProblemAlert } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { signupApi, type SignupInput, type SignupView } from './api';
import { BILLING_NS } from './i18n';

interface StartForm {
  companyName: string;
  taxCode: string;
  address?: string;
  fullName: string;
  email: string;
  phone?: string;
  sampleData: boolean;
  terms: boolean;
}

/** MST: 10 digits, or 10 digits-3 digits for a branch (the backend also checks the check digit). */
export const TAX_CODE = /^\d{10}(-\d{3})?$/;
/** A Vietnamese mobile number: 0 or +84 followed by 9 digits. */
export const VN_PHONE = /^(0|\+84)\d{9}$/;

/**
 * Public trial sign-up (BR-SAAS-004): company, tax code and contact, then the code sent by e-mail (and, when the
 * operator turned phone codes on, the code sent by SMS). A duplicate is held for review; otherwise the trial tenant
 * is provisioned and the owner receives the activation link.
 */
export function SignupPage() {
  const { t, i18n } = useTranslation(BILLING_NS);
  const [form] = Form.useForm<StartForm>();
  const [view, setView] = useState<SignupView | null>(null);
  const [address, setAddress] = useState<string | null>(null);
  const [code, setCode] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const call = async (fn: () => Promise<SignupView>) => {
    setBusy(true);
    setError(null);
    try {
      setView(await fn());
      setCode('');
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };
  const start = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    const campaign = new URLSearchParams(window.location.search).get('campaign');
    const body: SignupInput = {
      companyName: v.companyName.trim(),
      taxCode: v.taxCode.trim(),
      address: v.address?.trim() || null,
      fullName: v.fullName.trim(),
      email: v.email.trim(),
      phone: v.phone?.trim() || null,
      sampleData: v.sampleData,
      campaign,
      locale: i18n.language.startsWith('en') ? 'en-US' : 'vi-VN',
    };
    setAddress(body.address ?? null);
    await call(() => signupApi.start(body));
  };
  const status = view?.status;
  return (
    <div style={{ minHeight: '100vh', display: 'grid', placeItems: 'center', background: 'linear-gradient(135deg, #0d1b2a 0%, #1f6feb 100%)', padding: 16 }}>
      <div style={{ width: 'min(520px, 100%)' }}>
        <Card>
          <Typography.Title level={4} style={{ marginTop: 0 }}>
            {t('signup.title')}
          </Typography.Title>
          {error ? <ProblemAlert error={error} style={{ marginBottom: 16 }} /> : null}
          {!view ? (
            <Form<StartForm> form={form} layout="vertical" requiredMark={false} initialValues={{ sampleData: true, terms: false }}>
              <Typography.Paragraph type="secondary">{t('signup.hint')}</Typography.Paragraph>
              <Form.Item name="companyName" label={t('signup.company')} rules={[{ required: true, whitespace: true, message: t('validation.required') }]}>
                <Input maxLength={200} autoComplete="organization" />
              </Form.Item>
              <Form.Item name="taxCode" label={t('signup.taxCode')} rules={[{ required: true, pattern: TAX_CODE, message: t('validation.taxCode') }]}>
                <Input maxLength={14} inputMode="numeric" />
              </Form.Item>
              <Form.Item name="address" label={t('signup.address')}>
                <Input maxLength={300} autoComplete="street-address" />
              </Form.Item>
              <Form.Item name="fullName" label={t('signup.fullName')} rules={[{ required: true, whitespace: true, message: t('validation.required') }]}>
                <Input maxLength={150} autoComplete="name" />
              </Form.Item>
              <Form.Item name="email" label={t('signup.email')} rules={[{ required: true, message: t('validation.required') }, { type: 'email', message: t('validation.email') }]}>
                <Input maxLength={254} autoComplete="email" inputMode="email" />
              </Form.Item>
              <Form.Item name="phone" label={t('signup.phone')} rules={[{ pattern: VN_PHONE, message: t('validation.phone') }]}>
                <Input maxLength={12} autoComplete="tel" inputMode="tel" />
              </Form.Item>
              <Form.Item name="sampleData" valuePropName="checked">
                <Checkbox>{t('signup.sampleData')}</Checkbox>
              </Form.Item>
              <Form.Item
                name="terms"
                valuePropName="checked"
                rules={[{ validator: (_, v: boolean) => (v ? Promise.resolve() : Promise.reject(new Error(t('signup.termsRequired')))) }]}
              >
                <Checkbox>{t('signup.terms')}</Checkbox>
              </Form.Item>
              <Button type="primary" block loading={busy} onClick={() => void start()}>
                {t('signup.submit')}
              </Button>
            </Form>
          ) : status === 'PENDING_OTP' || status === 'PENDING_PHONE_OTP' ? (
            <>
              <Alert
                type="info"
                showIcon
                style={{ marginBottom: 16 }}
                message={status === 'PENDING_OTP' ? t('signup.emailCode') : t('signup.phoneCode')}
                description={view.otpExpiresAt ? t('signup.codeExpires', { at: formatDateTime(view.otpExpiresAt) }) : null}
              />
              <Input
                aria-label={t('signup.code')}
                placeholder={t('signup.code')}
                value={code}
                maxLength={6}
                inputMode="numeric"
                onChange={(e) => setCode(e.target.value.replace(/\D/g, ''))}
                style={{ marginBottom: 12 }}
              />
              <Button type="primary" block disabled={code.length !== 6} loading={busy} onClick={() => void call(() => signupApi.verify(view.signupId, code, address))}>
                {t('signup.verify')}
              </Button>
              <Button type="link" block disabled={busy} onClick={() => void call(() => signupApi.resend(view.signupId))}>
                {t('signup.resend')}
              </Button>
            </>
          ) : status === 'PROVISIONED' ? (
            <Result status="success" title={t('signup.done')} subTitle={t('signup.doneHint')} />
          ) : status === 'REVIEW' ? (
            <Result status="info" title={t('signup.review')} subTitle={t('signup.reviewHint')} />
          ) : (
            <Result status="warning" title={t('signup.rejected')} />
          )}
          <div style={{ marginTop: 16 }}>
            <Link to="/login">{t('signup.haveAccount')}</Link>
          </div>
        </Card>
      </div>
    </div>
  );
}
