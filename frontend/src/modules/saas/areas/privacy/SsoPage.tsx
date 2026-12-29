import { useEffect, useState } from 'react';
import { Alert, Button, Card, Checkbox, Drawer, Form, Input, Select, Space, Switch, Table, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { ApiProblem } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { SSO_MATCH_CLAIMS, SSO_PRESETS, type SsoConnectionRequest, type SsoConnectionView } from './api';
import { useRoles, useSsoCommands, useSsoConnections, useSsoPolicy } from './queries';
import { useBilingual, useStepUp } from './components';
import { PRIVACY_NS } from './i18n';

const SYNC_COLOURS: Record<string, string> = { SYNCED: 'green', PENDING: 'gold', FAILED: 'red' };

/** Which fields each preset needs (mirrors `SsoConnection.violations()`). */
export const PRESET_FIELDS: Record<string, string[]> = {
  GOOGLE: ['clientId', 'clientSecret'],
  ENTRA: ['clientId', 'clientSecret', 'entraTenant'],
  OIDC: ['clientId', 'clientSecret', 'issuer', 'authorizationUrl', 'tokenUrl', 'jwksUrl'],
  SAML: ['samlEntityId', 'samlSsoUrl', 'samlSigningCert'],
};

type FormValues = Omit<SsoConnectionRequest, 'emailDomains'> & { emailDomains?: string[] };

const EMPTY: Partial<FormValues> = { preset: 'GOOGLE', matchClaim: 'EMAIL', jitLink: true, enabled: false, emailDomains: [] };

/** Tenant SSO with Google Workspace / Microsoft Entra / OIDC / SAML, and "SSO only" by role (BR-SAAS-040/041). */
export function SsoPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const name = useBilingual();
  const feedback = useFeedback();
  const stepUp = useStepUp();
  const canEdit = usePermission(P.IDENTITY_POLICY_UPDATE);
  const list = useSsoConnections();
  const policy = useSsoPolicy();
  const roles = useRoles();
  const cmd = useSsoCommands();
  const [editing, setEditing] = useState<SsoConnectionView | 'new' | null>(null);
  const [form] = Form.useForm<FormValues>();
  const [policyForm] = Form.useForm<{ ssoOnlyRoleCodes: string[]; ownerPasswordKept: boolean }>();
  const preset = Form.useWatch('preset', form) ?? 'GOOGLE';
  const matchClaim = Form.useWatch('matchClaim', form);
  const current = editing && editing !== 'new' ? editing : null;

  useEffect(() => {
    if (policy.data) policyForm.setFieldsValue({ ssoOnlyRoleCodes: policy.data.ssoOnlyRoleCodes, ownerPasswordKept: policy.data.ownerPasswordKept });
  }, [policy.data, policyForm]);

  // back from the test sign-in (`?tested=<id>`): record it once, then drop the parameter
  useEffect(() => {
    const tested = new URLSearchParams(window.location.search).get('tested');
    if (!tested) return;
    const url = new URL(window.location.href);
    url.searchParams.delete('tested');
    window.history.replaceState(window.history.state, '', url.pathname + url.search);
    cmd.test.mutateAsync(tested).then(() => feedback.done(t('sso.testRecorded')), (e: unknown) => feedback.failed(e));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (!editing) return;
    form.resetFields();
    form.setFieldsValue(editing === 'new' ? EMPTY : { ...editing.connection, clientSecret: undefined });
  }, [editing, form]);

  const failed = (e: unknown) => {
    if (stepUp(e)) return;
    if (e instanceof ApiProblem && e.code === 'invalid-sso-connection' && e.problem.violations && typeof e.problem.violations === 'object') {
      form.setFields(Object.entries(e.problem.violations as Record<string, string>).map(([f, m]) => ({ name: f, errors: [m] })) as never);
      return;
    }
    feedback.failed(e);
  };

  const save = async () => {
    const v = await form.validateFields();
    const body: SsoConnectionRequest = {
      ...(current?.connection ?? {}),
      ...v,
      emailDomains: (v.emailDomains ?? []).map((d) => d.trim().toLowerCase()).filter(Boolean),
      clientSecret: v.clientSecret ? v.clientSecret : null,
    } as SsoConnectionRequest;
    try {
      await cmd.save.mutateAsync({ id: current?.id, version: current?.version, body });
      feedback.saved();
      setEditing(null);
    } catch (e) {
      failed(e);
    }
  };

  const run = async (fn: () => Promise<unknown>, message: string) => {
    try {
      await fn();
      feedback.done(message);
    } catch (e) {
      failed(e);
    }
  };

  const savePolicy = async () => {
    const v = await policyForm.validateFields();
    await run(
      () => cmd.policy.mutateAsync({ ssoOnlyRoleCodes: v.ssoOnlyRoleCodes ?? [], ownerPasswordKept: v.ownerPasswordKept ?? true, version: policy.data?.version ?? 0 }),
      t('sso.policySaved'),
    );
  };

  const field = (f: string, multiline = false) =>
    PRESET_FIELDS[preset]?.includes(f) ? (
      <Form.Item
        key={f}
        name={f}
        label={t(`sso.field.${f}`)}
        extra={f === 'clientSecret' && current?.clientSecretSet ? t('sso.secretKept') : undefined}
        rules={f === 'clientSecret' && current?.clientSecretSet ? [] : [{ required: true }]}
      >
        {f === 'clientSecret' ? <Input.Password autoComplete="new-password" /> : multiline ? <Input.TextArea rows={4} /> : <Input />}
      </Form.Item>
    ) : null;

  return (
    <div>
      <PageHeader
        title={t('sso.title')}
        subTitle={t('sso.subTitle')}
        extra={
          <PermissionGate anyOf={P.IDENTITY_POLICY_UPDATE}>
            <Button type="primary" onClick={() => setEditing('new')}>
              {t('sso.add')}
            </Button>
          </PermissionGate>
        }
      />
      <ProblemAlert error={list.error ?? policy.error} style={{ marginBottom: 12 }} />
      <Table<SsoConnectionView>
        rowKey="id"
        size="small"
        loading={list.isLoading}
        dataSource={list.data ?? []}
        pagination={false}
        style={{ marginBottom: 16 }}
        columns={[
          { title: t('sso.field.displayName'), render: (_, r) => r.connection.displayName },
          { title: t('sso.field.preset'), render: (_, r) => t(`sso.preset.${r.connection.preset}`) },
          { title: t('sso.field.matchClaim'), render: (_, r) => t(`sso.match.${r.connection.matchClaim}`) },
          { title: t('sso.field.emailDomains'), render: (_, r) => r.connection.emailDomains.map((d) => <Tag key={d}>{d}</Tag>) },
          {
            title: t('sso.status'),
            render: (_, r) => (
              <Space size={4} wrap>
                <Tag color={r.connection.enabled ? 'blue' : 'default'}>{r.connection.enabled ? t('sso.enabled') : t('sso.disabled')}</Tag>
                <Tag color={SYNC_COLOURS[r.syncStatus] ?? 'default'} title={r.syncError ?? undefined}>
                  {t(`sync.${r.syncStatus}`, { defaultValue: r.syncStatus })}
                </Tag>
                {r.syncedAt ? <Typography.Text type="secondary">{formatDateTime(r.syncedAt)}</Typography.Text> : null}
                <Tag color={r.testLoginAt ? 'green' : 'default'}>
                  {r.testLoginAt ? t('sso.tested', { at: formatDateTime(r.testLoginAt) }) : t('sso.untested')}
                </Tag>
              </Space>
            ),
          },
          {
            title: '',
            render: (_, r) =>
              canEdit ? (
                <Space size={4}>
                  <Button size="small" onClick={() => setEditing(r)}>
                    {t('sso.edit')}
                  </Button>
                  {r.connection.enabled && r.syncStatus === 'SYNCED' ? (
                    <Button size="small" href={r.testLoginUrl}>
                      {t('sso.testLogin')}
                    </Button>
                  ) : null}
                  <Button size="small" loading={cmd.push.isPending} onClick={() => void run(() => cmd.push.mutateAsync(r.id), t('sso.pushed'))}>
                    {t('sso.push')}
                  </Button>
                  <ConfirmButton size="small" danger title={t('sso.deleteConfirm')} onConfirm={() => run(() => cmd.remove.mutateAsync(r.id), t('sso.deleted'))}>
                    {t('sso.delete')}
                  </ConfirmButton>
                </Space>
              ) : null,
          },
        ]}
        expandable={{
          expandedRowRender: (r) => (
            <Space direction="vertical">
              <Typography.Text>
                {t('sso.redirectUri')}: <Typography.Text code copyable>{r.redirectUri}</Typography.Text>
              </Typography.Text>
              {r.syncError ? <Alert type="error" showIcon message={t('sync.FAILED')} description={r.syncError} /> : null}
            </Space>
          ),
        }}
      />
      <Card size="small" title={t('sso.policy')}>
        <Typography.Paragraph type="secondary">{t('sso.policyHint')}</Typography.Paragraph>
        {policy.data && policy.data.enabledConnections === 0 ? (
          <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('sso.noConnection')} />
        ) : null}
        {policy.data && policy.data.enabledConnections > 0 && policy.data.testedConnections === 0 ? (
          <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('sso.needTest')} />
        ) : null}
        {policy.data && policy.data.ssoOnlyRoleCodes.length > 0 && policy.data.localAdmins === 0 ? (
          <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('sso.noLocalAdmin')} />
        ) : null}
        {policy.data ? (
          <Typography.Paragraph type="secondary">{t('sso.localAdmins', { count: policy.data.localAdmins })}</Typography.Paragraph>
        ) : null}
        <Form form={policyForm} layout="vertical" disabled={!canEdit || !policy.data}>
          <Form.Item name="ssoOnlyRoleCodes" label={t('sso.ssoOnlyRoleCodes')}>
            <Select mode="multiple" allowClear options={(roles.data ?? []).map((r) => ({ value: r.code, label: name(r.nameVi, r.nameEn) }))} />
          </Form.Item>
          <Form.Item name="ownerPasswordKept" valuePropName="checked">
            <Checkbox>{t('sso.ownerPasswordKept')}</Checkbox>
          </Form.Item>
          <PermissionGate anyOf={P.IDENTITY_POLICY_UPDATE}>
            <Button type="primary" loading={cmd.policy.isPending} onClick={() => void savePolicy()}>
              {t('sso.savePolicy')}
            </Button>
          </PermissionGate>
        </Form>
      </Card>
      <Drawer
        open={editing !== null}
        width={560}
        title={current ? t('sso.editTitle', { name: current.connection.displayName }) : t('sso.add')}
        onClose={() => setEditing(null)}
        destroyOnClose
        extra={
          <Button type="primary" loading={cmd.save.isPending} onClick={() => void save()}>
            {t('sso.save')}
          </Button>
        }
      >
        <Form form={form} layout="vertical">
          <Form.Item name="preset" label={t('sso.field.preset')} rules={[{ required: true }]}>
            <Select disabled={!!current} options={SSO_PRESETS.map((p) => ({ value: p, label: t(`sso.preset.${p}`) }))} />
          </Form.Item>
          <Form.Item name="alias" label={t('sso.field.alias')} extra={t('sso.aliasHint')} rules={[{ required: true }, { pattern: /^[a-z0-9][a-z0-9-]{2,39}$/, message: t('sso.aliasHint') }]}>
            <Input disabled={!!current} />
          </Form.Item>
          <Form.Item name="displayName" label={t('sso.field.displayName')} rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          {field('entraTenant')}
          {field('issuer')}
          {field('clientId')}
          {field('clientSecret')}
          {field('authorizationUrl')}
          {field('tokenUrl')}
          {field('jwksUrl')}
          {field('samlEntityId')}
          {field('samlSsoUrl')}
          {field('samlSigningCert', true)}
          <Form.Item name="matchClaim" label={t('sso.field.matchClaim')} rules={[{ required: true }]}>
            <Select options={SSO_MATCH_CLAIMS.map((m) => ({ value: m, label: t(`sso.match.${m}`) }))} />
          </Form.Item>
          {matchClaim && matchClaim !== 'EMAIL' ? (
            <Form.Item name="claimName" label={t('sso.field.claimName')} extra={t('sso.claimNameHint')}>
              <Input />
            </Form.Item>
          ) : null}
          <Form.Item name="emailDomains" label={t('sso.field.emailDomains')} extra={t('sso.emailDomainsHint')}>
            <Select mode="tags" tokenSeparators={[',', ' ']} open={false} />
          </Form.Item>
          <Form.Item name="jitLink" valuePropName="checked" label={t('sso.field.jitLink')} extra={t('sso.jitLinkHint')}>
            <Switch />
          </Form.Item>
          <Form.Item name="enabled" valuePropName="checked" label={t('sso.field.enabled')}>
            <Switch />
          </Form.Item>
        </Form>
      </Drawer>
    </div>
  );
}
