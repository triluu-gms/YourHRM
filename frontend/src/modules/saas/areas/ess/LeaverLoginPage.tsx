import { Alert, Button, Card, Form, Input, Typography } from 'antd';
import { Link, useSearch } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { reauthenticate } from '@/shared/auth';
import { BrowserSupportNotice } from '@/shared/components';
import { ESS_NS } from './i18n';
import { ESS_PATHS } from './paths';

/**
 * Former-employee sign-in (US-SAAS-027). The one-time code belongs to the identity provider (ADR-0005: Keycloak owns
 * every credential and OTP), so this page only takes the personal e-mail and hands over to Keycloak through the BFF
 * (`/bff/login?login_hint=…`); Keycloak's e-mail OTP authenticator (SP-8) sends and checks the code and comes back
 * to the restricted landing page (payslips and PIT certificate only, Core's derived FORMER_EMPLOYEE role). Nothing
 * here says whether the address is known.
 */
export function LeaverLoginPage() {
  const { t } = useTranslation(ESS_NS);
  const search = useSearch({ strict: false }) as { reason?: string };
  const onFinish = (values: { email: string }) => {
    reauthenticate(ESS_PATHS.leaverHome, { loginHint: values.email.trim() });
  };
  return (
    <div
      style={{
        minHeight: '100vh',
        display: 'grid',
        placeItems: 'center',
        background: 'linear-gradient(135deg, #0d1b2a 0%, #1f6feb 100%)',
        padding: 16,
      }}
    >
      <div style={{ width: 'min(420px, 100%)' }}>
        <BrowserSupportNotice style={{ marginBottom: 12 }} />
        <Card>
          <Typography.Title level={4} style={{ marginTop: 0 }}>
            {t('leaver.request.title')}
          </Typography.Title>
          <Typography.Paragraph type="secondary">{t('leaver.request.hint')}</Typography.Paragraph>
          {search.reason ? (
            <Alert type="error" showIcon style={{ marginBottom: 16 }} message={t('leaver.error.generic')} />
          ) : null}
          <Form layout="vertical" onFinish={onFinish} requiredMark={false}>
            <Form.Item
              name="email"
              label={t('leaver.request.email')}
              rules={[
                { required: true, message: t('leaver.request.emailRequired') },
                { type: 'email', message: t('leaver.request.emailInvalid') },
              ]}
            >
              <Input autoComplete="email" inputMode="email" />
            </Form.Item>
            <Button type="primary" htmlType="submit" block>
              {t('leaver.request.submit')}
            </Button>
          </Form>
          <Typography.Paragraph type="secondary" style={{ marginTop: 16, fontSize: 12 }}>
            {t('leaver.request.noEmail')}
          </Typography.Paragraph>
          <Link to="/login">{t('leaver.request.employeeLogin')}</Link>
        </Card>
      </div>
    </div>
  );
}
