import { useEffect, useState } from 'react';
import { Alert, Button, Card, Form, Input, Popconfirm, Select, Space } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { reauthenticate, useMe, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { billingApi, needsStepUp, type Transfer } from './api';
import { useAcceptTransfer, useCancelTransfer, useStartTransfer, useTransfers } from './queries';
import { BILLING_NS } from './i18n';
import { BILLING_PATHS } from './paths';

/** Survives the step-up round trip: what the user was doing when the server asked for the second factor. */
const PENDING_KEY = 'yhrm.ownership.pending';

type Pending = { kind: 'start'; toUserAccountId: UUID; reason: string } | { kind: 'accept'; id: UUID };

/**
 * Tenant ownership transfer (BR-SAAS-020): the owner offers the ownership to an active user, who accepts within
 * 7 days; both steps need a fresh second factor (step-up). The TENANT_OWNER role then moves to the new owner.
 */
export function OwnershipPage() {
  const { t } = useTranslation(BILLING_NS);
  const me = useMe();
  const isOwner = usePermission(P.OWNERSHIP_TRANSFER);
  const q = useTransfers();
  const start = useStartTransfer();
  const cancel = useCancelTransfer();
  const accept = useAcceptTransfer();
  const fb = useFeedback();
  const [form] = Form.useForm<{ toUserAccountId: UUID; reason: string }>();
  const [search, setSearch] = useState('');
  const users = useQuery({ queryKey: ['saas', 'billing', 'users', search], queryFn: () => billingApi.users(search), enabled: isOwner });
  const myId = me.user.id;

  const run = async (p: Pending) => {
    try {
      if (p.kind === 'start') await start.mutateAsync({ toUserAccountId: p.toUserAccountId, reason: p.reason });
      else await accept.mutateAsync(p.id);
      sessionStorage.removeItem(PENDING_KEY);
      fb.saved();
      form.resetFields();
    } catch (e) {
      if (needsStepUp(e)) {
        sessionStorage.setItem(PENDING_KEY, JSON.stringify(p));
        reauthenticate(BILLING_PATHS.ownership, { acr: 'step-up' });
      }
    }
  };

  // back from the step-up login: finish what was started
  useEffect(() => {
    const raw = sessionStorage.getItem(PENDING_KEY);
    if (!raw) return;
    sessionStorage.removeItem(PENDING_KEY);
    try {
      void run(JSON.parse(raw) as Pending);
    } catch {
      // ignore a broken value
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (v) await run({ kind: 'start', toUserAccountId: v.toUserAccountId, reason: v.reason.trim() });
  };
  const offers = (q.data ?? []).filter((x) => x.status === 'PENDING_ACCEPTANCE' && x.toUserId === myId);
  const error = [start.error, accept.error, cancel.error].find((e) => e && !needsStepUp(e));
  return (
    <div>
      <PageHeader title={t('ownership.title')} subTitle={t('ownership.subTitle')} />
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      {offers.map((o) => (
        <Alert
          key={o.id}
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('ownership.offer', { expiresAt: formatDateTime(o.expiresAt) })}
          description={o.reason}
          action={
            <Popconfirm title={t('ownership.acceptConfirm')} okText={t('action.confirm')} cancelText={t('action.cancel')} onConfirm={() => void run({ kind: 'accept', id: o.id })}>
              <Button type="primary" loading={accept.isPending}>
                {t('ownership.accept')}
              </Button>
            </Popconfirm>
          }
        />
      ))}
      {isOwner ? (
        <Card size="small" title={t('ownership.start')} style={{ marginBottom: 16, maxWidth: 640 }}>
          <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('ownership.startHint')} />
          <Form form={form} layout="vertical">
            <Form.Item name="toUserAccountId" label={t('ownership.newOwner')} rules={[{ required: true, message: t('validation.required') }]}>
              <Select
                showSearch
                filterOption={false}
                onSearch={setSearch}
                loading={users.isLoading}
                options={(users.data?.items ?? [])
                  .filter((u) => u.id !== myId)
                  .map((u) => ({ value: u.id, label: `${u.displayName ?? u.login}${u.email ? ` (${u.email})` : ''}` }))}
              />
            </Form.Item>
            <Form.Item name="reason" label={t('field.reason')} rules={[{ required: true, whitespace: true, message: t('validation.required') }]}>
              <Input.TextArea rows={2} maxLength={500} />
            </Form.Item>
            <Button type="primary" loading={start.isPending} onClick={() => void submit()}>
              {t('ownership.send')}
            </Button>
          </Form>
        </Card>
      ) : null}
      <DataTable<Transfer>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.createdAt'), dataIndex: 'createdAt', render: formatDateTime },
          { title: t('ownership.path'), dataIndex: 'path', render: (p: string) => t(`path.${p}`) },
          { title: t('field.reason'), dataIndex: 'reason' },
          { title: t('ownership.expiresAt'), dataIndex: 'expiresAt', render: formatDateTime },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={{ [s]: t(`status.${s}`, { defaultValue: s }) }} /> },
          {
            title: '',
            key: 'actions',
            render: (_, r) =>
              isOwner && r.status === 'PENDING_ACCEPTANCE' && r.path === 'OWNER_INITIATED' ? (
                <Space>
                  <Popconfirm title={t('ownership.cancelConfirm')} okText={t('action.confirm')} cancelText={t('action.cancel')} onConfirm={() => cancel.mutate(r.id)}>
                    <Button size="small">{t('ownership.cancel')}</Button>
                  </Popconfirm>
                </Space>
              ) : null,
          },
        ]}
      />
    </div>
  );
}
