import { Alert, Button, Card, Radio, Space, Table, Tag, Typography } from 'antd';
import { KeyOutlined, LogoutOutlined, MobileOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { bffLogout, meQueryOptions, PermissionGate, saveMyLocale, useMe } from '@/shared/auth';
import { changeLanguage, rememberLanguage, toLocale, toUiLanguage, type UiLanguage } from '@/shared/i18n';
import { ConfirmButton, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { keycloakActionUrl, type MySession } from './api';
import { useEndSession, useLogoutEverywhere, useMyIdentity } from './queries';
import { ESS_NS } from './i18n';
import { LinkedAccountsCard } from './LinkedAccountsCard';
import { ESS_PATHS } from './paths';

const cardStyle = { marginBottom: 16 };

/**
 * My account and security (US-SAAS-054): password and authenticator hand-off to Keycloak, my MFA status, the UI
 * language, my open sessions (end one) and "log out everywhere". Identity, roles and permissions stay on Core's profile page (`/core/me`), which
 * this page links to instead of repeating.
 */
export function AccountSecurityPage() {
  const { t, i18n } = useTranslation(ESS_NS);
  const me = useMe();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const feedback = useFeedback();
  const logoutEverywhere = useLogoutEverywhere();
  const identity = useMyIdentity();
  const endSession = useEndSession();
  const lang = toUiLanguage(i18n.language);

  const onLanguage = (next: UiLanguage) => {
    rememberLanguage(next);
    void changeLanguage(next);
    saveMyLocale(toLocale(next))
      .then((updated) => {
        queryClient.setQueryData(meQueryOptions().queryKey, updated);
        feedback.saved(t('account.language.saved'));
      })
      .catch(feedback.failed);
  };

  // Every Keycloak session ends, this browser's included: tell the user how many, then leave through the BFF.
  const onLogoutEverywhere = () =>
    logoutEverywhere.mutateAsync().then(async (r) => {
      feedback.done(t('account.sessions.ended', { count: r.sessionsEnded }));
      await bffLogout();
      rememberLanguage(null);
      queryClient.clear();
      void navigate({ to: '/login', replace: true });
    }, () => undefined);

  return (
    <div style={{ maxWidth: 880 }}>
      <PageHeader
        title={t('account.title')}
        subTitle={t('account.subtitle')}
        extra={
          <Space wrap>
            <Link to="/core/me">{t('account.viewProfile')}</Link>
            <PermissionGate anyOf={P.PRIVACY_SELF}>
              <Link to={ESS_PATHS.privacy}>{t('account.viewPrivacy')}</Link>
            </PermissionGate>
          </Space>
        }
      />

      <Card title={t('account.signedInAs', { login: me.user.login })} size="small" style={cardStyle}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          {t('account.identityHint', { tenant: me.tenant.name ?? me.tenant.slug ?? '' })}
        </Typography.Paragraph>
      </Card>

      <LinkedAccountsCard />

      <Card title={t('account.password.title')} size="small" style={cardStyle}>
        <Typography.Paragraph>{t('account.password.hint')}</Typography.Paragraph>
        <Button icon={<KeyOutlined />} href={keycloakActionUrl('UPDATE_PASSWORD', ESS_PATHS.account)}>
          {t('account.password.change')}
        </Button>
      </Card>

      <Card title={t('account.mfa.title')} size="small" style={cardStyle}>
        <Typography.Paragraph>{t('account.mfa.hint')}</Typography.Paragraph>
        <ul style={{ paddingLeft: 20, marginTop: 0 }}>
          <li>{t('account.mfa.methodTotp')}</li>
          <li>{t('account.mfa.methodEmail')}</li>
        </ul>
        {identity.data?.loginMode === 'EMAIL_OTP' ? (
          <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('account.mfa.emailOtp')} />
        ) : identity.data ? (
          <Space wrap style={{ marginBottom: 12 }}>
            <Tag color={identity.data.mfaEnrolled ? 'green' : 'default'}>
              {t(identity.data.mfaEnrolled ? 'account.mfa.enrolled' : 'account.mfa.notEnrolled')}
            </Tag>
            <Tag color={identity.data.mfaRequired ? 'orange' : 'default'}>
              {t(identity.data.mfaRequired ? 'account.mfa.required' : 'account.mfa.optional')}
            </Tag>
          </Space>
        ) : (
          <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('account.mfa.statusAtSignIn')} />
        )}
        <Button icon={<MobileOutlined />} href={keycloakActionUrl('CONFIGURE_TOTP', ESS_PATHS.account)}>
          {t('account.mfa.configure')}
        </Button>
      </Card>

      <Card title={t('account.language.title')} size="small" style={cardStyle}>
        <Typography.Paragraph>{t('account.language.hint')}</Typography.Paragraph>
        <Radio.Group
          aria-label={t('account.language.title')}
          value={lang}
          onChange={(e) => onLanguage(e.target.value as UiLanguage)}
          optionType="button"
          options={[
            { value: 'vi', label: t('common:common.vietnamese') },
            { value: 'en', label: t('common:common.english') },
          ]}
        />
      </Card>

      <Card title={t('account.sessions.title')} size="small" style={cardStyle}>
        <Typography.Paragraph>{t('account.sessions.hint')}</Typography.Paragraph>
        {identity.error ? <ProblemAlert error={identity.error} style={{ marginBottom: 12 }} /> : null}
        {endSession.error ? <ProblemAlert error={endSession.error} style={{ marginBottom: 12 }} /> : null}
        <Table<MySession>
          size="small"
          rowKey="id"
          loading={identity.isLoading}
          dataSource={identity.data?.sessions ?? []}
          pagination={false}
          scroll={{ x: 'max-content' }}
          locale={{ emptyText: t('account.sessions.none') }}
          style={{ marginBottom: 12 }}
          columns={[
            {
              title: t('account.sessions.device'),
              key: 'clients',
              render: (_, r) => (
                <Space wrap size={4}>
                  {r.clients.join(', ') || '—'}
                  {r.current ? <Tag color="blue">{t('account.sessions.thisDevice')}</Tag> : null}
                </Space>
              ),
            },
            { title: t('account.sessions.ip'), dataIndex: 'ipAddress', render: (v?: string | null) => v ?? '—' },
            { title: t('account.sessions.started'), dataIndex: 'started', render: (v?: string | null) => formatDateTime(v) },
            {
              title: t('account.sessions.lastAccess'),
              dataIndex: 'lastAccess',
              render: (v?: string | null) => formatDateTime(v),
            },
            {
              key: 'end',
              render: (_, r) =>
                r.current ? null : (
                  <ConfirmButton
                    size="small"
                    title={t('account.sessions.endConfirm')}
                    loading={endSession.isPending && endSession.variables === r.id}
                    onConfirm={() =>
                      endSession.mutateAsync(r.id).then(() => feedback.done(t('account.sessions.endedOne')), () => undefined)
                    }
                  >
                    {t('account.sessions.end')}
                  </ConfirmButton>
                ),
            },
          ]}
        />
        {logoutEverywhere.error ? <ProblemAlert error={logoutEverywhere.error} style={{ marginBottom: 12 }} /> : null}
        <ConfirmButton
          danger
          icon={<LogoutOutlined />}
          loading={logoutEverywhere.isPending}
          title={t('account.sessions.confirm')}
          onConfirm={onLogoutEverywhere}
        >
          {t('account.sessions.logoutEverywhere')}
        </ConfirmButton>
      </Card>
    </div>
  );
}
