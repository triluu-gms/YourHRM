import { useEffect, useState } from 'react';
import { Alert, Button, Card, ConfigProvider, Form, Input, Typography } from 'antd';
import { SafetyCertificateOutlined } from '@ant-design/icons';
import { useNavigate, useSearch } from '@tanstack/react-router';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { loginMode } from '@/shared/auth';
import { PLATFORM_NS } from '../../../i18n';
import { platformLogin, platformSessionKey, platformSessionQueryOptions, redirectToOperatorIdp } from '../session';
import { OPERATOR_COLOURS, operatorTheme } from './theme';

/** Only console paths are valid return targets: an operator is never sent into a tenant screen. */
export function safeReturnTo(target: string | undefined): string {
  return target && target.startsWith('/platform') && !target.startsWith('/platform/login') ? target : '/platform';
}

/** Operator sign-in (`/platform/login`): its own page and session, posted to `/bff/platform/login`. */
export function PlatformLoginPage() {
  const { t } = useTranslation(PLATFORM_NS);
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const search = useSearch({ strict: false }) as { redirect?: string; reason?: string };
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const returnTo = safeReturnTo(search.redirect);

  useEffect(() => {
    if (loginMode === 'redirect') {
      redirectToOperatorIdp(returnTo);
      return;
    }
    // Already signed in (back button): skip the form unless the API refused the session.
    if (!search.reason) {
      void queryClient.fetchQuery(platformSessionQueryOptions()).then((s) => {
        if (s.authenticated) void navigate({ to: returnTo, replace: true });
      });
    }
  }, [navigate, queryClient, returnTo, search.reason]);

  const onFinish = async (values: { username: string; password: string }) => {
    setSubmitting(true);
    setError(null);
    try {
      await platformLogin(values.username, values.password);
      queryClient.removeQueries({ queryKey: ['platform'] });
      await queryClient.fetchQuery({ ...platformSessionQueryOptions(), queryKey: platformSessionKey });
      void navigate({ to: returnTo, replace: true });
    } catch (e) {
      const code = (e as { code?: string }).code ?? 'generic';
      setError(t(`error.${code}`, { ns: 'common', defaultValue: (e as Error).message }));
    } finally {
      setSubmitting(false);
    }
  };

  if (loginMode === 'redirect') {
    return <div style={{ padding: 48, textAlign: 'center' }}>{t('login.redirecting')}</div>;
  }

  return (
    <ConfigProvider theme={operatorTheme}>
      <div
        style={{
          minHeight: '100vh',
          display: 'grid',
          placeItems: 'center',
          padding: 16,
          background: `repeating-linear-gradient(135deg, ${OPERATOR_COLOURS.sider} 0 24px, ${OPERATOR_COLOURS.siderSub} 24px 48px)`,
        }}
      >
        <Card style={{ width: 'min(420px, 100%)', borderTop: `6px solid ${OPERATOR_COLOURS.band}` }}>
          <Typography.Text strong style={{ color: OPERATOR_COLOURS.primary, letterSpacing: 1, fontSize: 12 }}>
            <SafetyCertificateOutlined /> {t('shell.badge')}
          </Typography.Text>
          <Typography.Title level={3} style={{ marginTop: 8 }}>
            {t('login.title')}
          </Typography.Title>
          <Typography.Paragraph type="secondary">{t('login.subtitle')}</Typography.Paragraph>
          {search.reason && !error ? (
            <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={t('login.expired')} />
          ) : null}
          {error ? <Alert type="error" showIcon style={{ marginBottom: 16 }} message={error} /> : null}
          <Form layout="vertical" onFinish={onFinish} requiredMark={false}>
            <Form.Item name="username" label={t('login.username')} rules={[{ required: true }]}>
              <Input autoComplete="username" autoFocus />
            </Form.Item>
            <Form.Item name="password" label={t('login.password')} rules={[{ required: true }]}>
              <Input.Password autoComplete="current-password" />
            </Form.Item>
            <Button type="primary" htmlType="submit" block loading={submitting}>
              {t('login.submit')}
            </Button>
          </Form>
          {import.meta.env.DEV ? (
            <Typography.Paragraph type="secondary" style={{ marginTop: 16, marginBottom: 0, fontSize: 12 }}>
              {t('login.devHint')}
            </Typography.Paragraph>
          ) : null}
        </Card>
      </div>
    </ConfigProvider>
  );
}
