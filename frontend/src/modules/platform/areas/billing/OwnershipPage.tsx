import { useState } from 'react';
import { Alert, Button, Form, Input, Popconfirm, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, FormDrawer, PageHeader } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { ReasonModal, TenantPicker, useConsoleFeedback, useTarget } from '../console/common';
import { usePlatformOperator, usePlatformRole } from '../console/session';
import type { Transfer } from './api';
import { BillingProblem, BillingRoles, BillingStatus } from './common';
import { useApproveTransfer, useRejectTransfer, useRequestTransfer, useTransfers } from './queries';
import { BILLING_NS } from './i18n';

interface RequestForm {
  tenantId: UUID;
  toUserAccountId: UUID;
  reason: string;
  evidenceRef: string;
}

/**
 * Tenant ownership transfers (BR-SAAS-020). Owner-initiated ones are only shown; when the owner cannot be reached the
 * vendor records a transfer backed by documents of legal authority, approved by ANOTHER commercial admin (four eyes).
 */
export function OwnershipPage() {
  const { t } = useTranslation(BILLING_NS);
  const [tenantId, setTenantId] = useState<UUID | undefined>();
  const q = useTransfers(tenantId);
  const me = usePlatformOperator();
  const canEdit = usePlatformRole(...BillingRoles.EDIT);
  const request = useRequestTransfer();
  const approve = useApproveTransfer();
  const reject = useRejectTransfer();
  const rejecting = useTarget<Transfer>();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<RequestForm>();
  const fb = useConsoleFeedback();
  const submit = async () => {
    let v: RequestForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await request.mutateAsync({ tenantId: v.tenantId, body: { toUserAccountId: v.toUserAccountId.trim(), reason: v.reason.trim(), evidenceRef: v.evidenceRef.trim() } });
      fb.done(t('ownership.requested'));
      setOpen(false);
    } catch {
      // shown in the drawer
    }
  };
  return (
    <div>
      <PageHeader
        title={t('ownership.title')}
        subTitle={t('ownership.subTitle')}
        extra={
          canEdit ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
              {t('ownership.new')}
            </Button>
          ) : null
        }
      />
      <TenantPicker allowClear placeholder={t('field.tenant')} style={{ width: 280, marginBottom: 12 }} value={tenantId} onChange={setTenantId} />
      <BillingProblem error={approve.error} style={{ marginBottom: 12 }} />
      <DataTable<Transfer>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.createdAt'), dataIndex: 'createdAt', render: formatDateTime },
          { title: t('ownership.path'), dataIndex: 'path', render: (p: string) => t(`path.${p}`) },
          { title: t('field.reason'), dataIndex: 'reason' },
          { title: t('ownership.evidence'), dataIndex: 'evidenceRef' },
          { title: t('ownership.expiresAt'), dataIndex: 'expiresAt', render: formatDateTime },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <BillingStatus status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, r) => {
              if (!canEdit || r.status !== 'PENDING_APPROVAL') return null;
              if (r.requestedByOperator && r.requestedByOperator === me.operatorId) {
                return <span>{t('ownership.waitingOther')}</span>;
              }
              return (
                <Space>
                  <Popconfirm
                    title={t('ownership.approveConfirm')}
                    okText={t('action.confirm')}
                    cancelText={t('action.cancel')}
                    onConfirm={() => approve.mutate({ tenantId: r.tenantId, id: r.id }, { onSuccess: () => fb.done(t('ownership.completed')) })}
                  >
                    <Button size="small" type="primary">
                      {t('action.approve')}
                    </Button>
                  </Popconfirm>
                  <Button size="small" danger onClick={() => rejecting.open(r)}>
                    {t('action.reject')}
                  </Button>
                </Space>
              );
            },
          },
        ]}
      />
      <FormDrawer open={open} onClose={() => setOpen(false)} title={t('ownership.new')} onSubmit={() => void submit()} submitting={request.isPending} error={request.error}>
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('ownership.fourEyes')} />
        <Form<RequestForm> form={form} layout="vertical" preserve={false}>
          <Form.Item name="tenantId" label={t('field.tenant')} rules={[{ required: true, message: t('validation.required') }]}>
            <TenantPicker />
          </Form.Item>
          <Form.Item name="toUserAccountId" label={t('ownership.toUser')} rules={[{ required: true, whitespace: true, message: t('validation.required') }]} extra={t('ownership.toUserHint')}>
            <Input />
          </Form.Item>
          <Form.Item name="reason" label={t('field.reason')} rules={[{ required: true, whitespace: true, message: t('validation.required') }]}>
            <Input.TextArea rows={2} maxLength={500} />
          </Form.Item>
          <Form.Item name="evidenceRef" label={t('ownership.evidence')} rules={[{ required: true, whitespace: true, message: t('validation.required') }]} extra={t('ownership.evidenceHint')}>
            <Input.TextArea rows={2} maxLength={500} />
          </Form.Item>
        </Form>
      </FormDrawer>
      <ReasonModal
        open={!!rejecting.target}
        title={t('ownership.reject')}
        danger
        onCancel={rejecting.close}
        submitting={reject.isPending}
        error={reject.error}
        onSubmit={(note) => {
          const r = rejecting.target;
          if (r) reject.mutate({ tenantId: r.tenantId, id: r.id, note }, { onSuccess: () => rejecting.close() });
        }}
      />
    </div>
  );
}
