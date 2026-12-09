import { useEffect } from 'react';
import { Alert, Button, Card, Checkbox, Col, Form, InputNumber, Row, Select, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { ApiProblem } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import type { IdentityPolicy } from './api';
import { useEnforceMfa, usePolicy, usePushPolicy, useRoles, useUpdatePolicy } from './queries';
import { useBilingual } from './components';
import { PRIVACY_NS } from './i18n';

/** Mirrors `IdentityPolicy.violations()` so the form reports every broken rule before the round trip. */
export function policyViolations(p: IdentityPolicy): Record<string, string> {
  const v: Record<string, string> = {};
  if (p.passwordMinLength < 8 || p.passwordMinLength > 128) v.passwordMinLength = 'range.passwordMinLength';
  if (p.passwordMinUpper + p.passwordMinLower + p.passwordMinDigits + p.passwordMinSpecial > p.passwordMinLength) v.complexity = 'range.complexity';
  if (p.passwordHistory < 0 || p.passwordHistory > 24) v.passwordHistory = 'range.passwordHistory';
  if (p.passwordMaxAgeDays != null && (p.passwordMaxAgeDays < 1 || p.passwordMaxAgeDays > 3650)) v.passwordMaxAgeDays = 'range.passwordMaxAgeDays';
  if (p.lockoutMaxFailures < 3 || p.lockoutMaxFailures > 20) v.lockoutMaxFailures = 'range.lockoutMaxFailures';
  if (p.lockoutMinutes < 1 || p.lockoutMinutes > 1440) v.lockoutMinutes = 'range.lockoutMinutes';
  if (p.sessionIdleMinutes < 5 || p.sessionIdleMinutes > 720) v.sessionIdleMinutes = 'range.sessionIdleMinutes';
  if (p.sessionMaxHours < 1 || p.sessionMaxHours > 720) v.sessionMaxHours = 'range.sessionMaxHours';
  else if (p.sessionIdleMinutes > p.sessionMaxHours * 60) v.sessionIdleMinutes = 'range.idleLongerThanMax';
  if (p.sessionMaxConcurrent != null && (p.sessionMaxConcurrent < 1 || p.sessionMaxConcurrent > 50)) v.sessionMaxConcurrent = 'range.sessionMaxConcurrent';
  if (p.activationLinkHours < 1 || p.activationLinkHours > 720) v.activationLinkHours = 'range.activationLinkHours';
  if (p.activationMaxResends < 0 || p.activationMaxResends > 20) v.activationMaxResends = 'range.activationMaxResends';
  return v;
}

const SYNC_COLOURS: Record<string, string> = { SYNCED: 'green', PENDING: 'gold', FAILED: 'red' };

/** Password, MFA-by-role and session policy, pushed to the identity provider (US-SAAS-022/024/025). */
export function SecurityPolicyPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const name = useBilingual();
  const feedback = useFeedback();
  const canEdit = usePermission(P.IDENTITY_POLICY_UPDATE);
  const q = usePolicy();
  const roles = useRoles();
  const update = useUpdatePolicy();
  const push = usePushPolicy();
  const enforce = useEnforceMfa();
  const [form] = Form.useForm<IdentityPolicy>();
  const view = q.data;

  useEffect(() => {
    if (view) form.setFieldsValue(view.policy);
  }, [view, form]);

  const save = async () => {
    const values = { ...view?.policy, ...(await form.validateFields()) } as IdentityPolicy;
    const local = policyViolations(values);
    if (Object.keys(local).length > 0) {
      form.setFields(
        Object.entries(local).map(([field, key]) => ({ name: field === 'complexity' ? 'passwordMinLength' : field, errors: [t(key)] })) as never,
      );
      return;
    }
    try {
      await update.mutateAsync({ policy: values, version: view?.version ?? 0 });
      feedback.saved();
    } catch (e) {
      if (e instanceof ApiProblem && e.code === 'invalid-identity-policy' && e.problem.violations && typeof e.problem.violations === 'object') {
        form.setFields(
          Object.entries(e.problem.violations as Record<string, string>).map(([field, message]) => ({
            name: field === 'complexity' ? 'passwordMinLength' : field,
            errors: [message],
          })) as never,
        );
      }
    }
  };

  const doPush = async () => {
    try {
      await push.mutateAsync();
      feedback.done(t('policy.pushed'));
    } catch (e) {
      feedback.failed(e);
    }
  };

  const doEnforce = async () => {
    try {
      const r = await enforce.mutateAsync();
      feedback.done(t('policy.enforced', { users: r.users, required: r.required, changed: r.changed }));
    } catch (e) {
      feedback.failed(e);
    }
  };

  const num = (field: keyof IdentityPolicy, min: number, max: number, nullable = false) => (
    <Form.Item name={field} label={t(`policy.${field}`)} rules={nullable ? [] : [{ required: true }]} extra={nullable ? t(`policy.${field}Hint`) : undefined}>
      <InputNumber min={min} max={max} style={{ width: '100%' }} disabled={!canEdit} />
    </Form.Item>
  );

  return (
    <div>
      <PageHeader
        title={t('policy.title')}
        subTitle={t('policy.subTitle')}
        extra={
          <PermissionGate anyOf={P.IDENTITY_POLICY_UPDATE}>
            <ConfirmButton loading={push.isPending} title={t('policy.pushConfirm')} onConfirm={doPush}>
              {t('policy.push')}
            </ConfirmButton>
            <Button type="primary" loading={update.isPending} onClick={() => void save()}>
              {t('policy.save')}
            </Button>
          </PermissionGate>
        }
      />
      <ProblemAlert error={q.error ?? update.error} style={{ marginBottom: 12 }} />
      {view ? (
        <Space wrap style={{ marginBottom: 12 }}>
          <Tag>{view.defaults ? t('policy.defaults') : t('policy.version', { version: view.version })}</Tag>
          {view.syncStatus ? (
            <Tag color={SYNC_COLOURS[view.syncStatus] ?? 'default'}>{t(`sync.${view.syncStatus}`, { defaultValue: view.syncStatus })}</Tag>
          ) : null}
          {view.syncedAt ? <Typography.Text type="secondary">{t('policy.syncedAt', { at: formatDateTime(view.syncedAt) })}</Typography.Text> : null}
        </Space>
      ) : null}
      {view?.syncStatus === 'FAILED' ? (
        <Alert type="error" showIcon style={{ marginBottom: 12 }} message={t('policy.syncFailed')} description={view.syncError ?? undefined} />
      ) : null}
      <Form form={form} layout="vertical" disabled={!view}>
        <Row gutter={16}>
          <Col xs={24} lg={12}>
            <Card size="small" title={t('policy.password')} style={{ marginBottom: 16 }}>
              <Row gutter={12}>
                <Col span={12}>{num('passwordMinLength', 8, 128)}</Col>
                <Col span={12}>{num('passwordHistory', 0, 24)}</Col>
                <Col span={6}>{num('passwordMinUpper', 0, 128)}</Col>
                <Col span={6}>{num('passwordMinLower', 0, 128)}</Col>
                <Col span={6}>{num('passwordMinDigits', 0, 128)}</Col>
                <Col span={6}>{num('passwordMinSpecial', 0, 128)}</Col>
                <Col span={12}>{num('passwordMaxAgeDays', 1, 3650, true)}</Col>
                <Col span={12}>
                  <Form.Item name="passwordBreachedCheck" valuePropName="checked" label=" ">
                    <Checkbox disabled={!canEdit}>{t('policy.passwordBreachedCheck')}</Checkbox>
                  </Form.Item>
                </Col>
                <Col span={12}>{num('lockoutMaxFailures', 3, 20)}</Col>
                <Col span={12}>{num('lockoutMinutes', 1, 1440)}</Col>
              </Row>
            </Card>
            <Card size="small" title={t('policy.sessions')} style={{ marginBottom: 16 }}>
              <Row gutter={12}>
                <Col span={8}>{num('sessionIdleMinutes', 5, 720)}</Col>
                <Col span={8}>{num('sessionMaxHours', 1, 720)}</Col>
                <Col span={8}>{num('sessionMaxConcurrent', 1, 50, true)}</Col>
              </Row>
            </Card>
          </Col>
          <Col xs={24} lg={12}>
            <Card
              size="small"
              title={t('policy.mfa')}
              style={{ marginBottom: 16 }}
              extra={
                <PermissionGate anyOf={P.USER_MFA_RESET}>
                  <ConfirmButton size="small" loading={enforce.isPending} title={t('policy.enforceConfirm')} onConfirm={doEnforce}>
                    {t('policy.enforce')}
                  </ConfirmButton>
                </PermissionGate>
              }
            >
              <Typography.Paragraph>
                {t('policy.privilegedRoles')}{' '}
                {(view?.privilegedRoles ?? []).map((r) => {
                  const role = roles.data?.find((x) => x.code === r);
                  return (
                    <Tag key={r} color="purple" title={r}>
                      {role ? name(role.nameVi, role.nameEn) : r}
                    </Tag>
                  );
                })}
              </Typography.Paragraph>
              <Form.Item name="mfaExtraRoleCodes" label={t('policy.mfaExtraRoleCodes')} extra={t('policy.mfaExtraRoleCodesHint')}>
                <Select
                  mode="multiple"
                  allowClear
                  disabled={!canEdit}
                  options={(roles.data ?? [])
                    .filter((r) => !(view?.privilegedRoles ?? []).includes(r.code))
                    .map((r) => ({ value: r.code, label: name(r.nameVi, r.nameEn) }))}
                />
              </Form.Item>
              <Form.Item name="mfaEssRequired" valuePropName="checked" style={{ marginBottom: 8 }}>
                <Checkbox disabled={!canEdit}>{t('policy.mfaEssRequired')}</Checkbox>
              </Form.Item>
              <Form.Item name="mfaEmailOtpAllowed" valuePropName="checked">
                <Checkbox disabled={!canEdit}>{t('policy.mfaEmailOtpAllowed')}</Checkbox>
              </Form.Item>
            </Card>
            <Card size="small" title={t('policy.activation')}>
              <Row gutter={12}>
                <Col span={12}>{num('activationLinkHours', 1, 720)}</Col>
                <Col span={12}>{num('activationMaxResends', 0, 20)}</Col>
              </Row>
            </Card>
          </Col>
        </Row>
      </Form>
    </div>
  );
}
