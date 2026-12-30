import { useState } from 'react';
import { Alert, Button, Form, Input, InputNumber, Modal, Radio, Select, Space, Switch, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate, TenantSelect, hasRole, useOperator, useTenantName } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { CONTENT_NS } from '../i18n';
import { ACCESS_MODES, BREAK_GLASS_STATUSES, MAX_BREAK_GLASS_HOURS, breakGlassActions, type BreakGlassRequestBody, type BreakGlassView } from './api';
import { useBreakGlassCommand, useBreakGlassRequests } from './queries';

/**
 * Automated two-person break-glass (BR-SAAS-036): a PLATFORM_OPS operator requests emergency access to named tenants
 * for an incident; a second vendor person (never the requester) approves or rejects; either of them ends it early,
 * otherwise it expires after at most 4 hours. Tenants are notified at approval.
 */
export function BreakGlassRequestsPage() {
  const { t } = useTranslation(CONTENT_NS);
  const labels = { ...useStatusLabels(), ...(t('bgr.status', { returnObjects: true }) as Record<string, string>) };
  const tenantName = useTenantName();
  const feedback = useFeedback();
  const me = useOperator().data;
  const [status, setStatus] = useState<string | undefined>();
  const q = useBreakGlassRequests(status);
  const cmd = useBreakGlassCommand();
  const [requesting, setRequesting] = useState(false);
  const [deciding, setDeciding] = useState<{ r: BreakGlassView; action: 'approve' | 'reject' | 'review' } | null>(null);
  const [note, setNote] = useState('');
  const run = async (c: Parameters<typeof cmd.mutateAsync>[0]) => {
    try {
      await cmd.mutateAsync(c);
      feedback.done();
      return true;
    } catch (e) {
      feedback.failed(e);
      return false;
    }
  };
  return (
    <div>
      <PageHeader
        title={t('bgr.title')}
        subTitle={t('bgr.subTitle')}
        extra={
          <RoleGate anyOf={R.PLATFORM_OPS}>
            <Button type="primary" danger icon={<PlusOutlined />} onClick={() => setRequesting(true)}>
              {t('bgr.request')}
            </Button>
          </RoleGate>
        }
      />
      <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('bgr.hint', { hours: MAX_BREAK_GLASS_HOURS })} />
      <Space wrap style={{ marginBottom: 12 }}>
        <Select
          allowClear
          aria-label={t('common.status')}
          placeholder={t('common.status')}
          style={{ width: 200 }}
          value={status}
          onChange={setStatus}
          options={BREAK_GLASS_STATUSES.map((s) => ({ value: s, label: labels[s] ?? s }))}
        />
      </Space>
      <DataTable<BreakGlassView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('bg.incidentRef'), dataIndex: 'incidentRef' },
          { title: t('bg.tenants'), dataIndex: 'tenantIds', render: (ids: UUID[]) => ids.map((id) => <Tag key={id}>{tenantName(id)}</Tag>) },
          {
            title: t('support.accessMode'),
            dataIndex: 'accessMode',
            render: (m: string, r) => (
              <span>
                {t(`support.mode.${m}`, { defaultValue: m })}
                {r.includesSensitive ? <Tag color="red" style={{ marginLeft: 4 }}>{t('support.sensitive')}</Tag> : null}
              </span>
            ),
          },
          { title: t('bgr.requestedBy'), dataIndex: 'requestedByName' },
          { title: t('bgr.decidedBy'), dataIndex: 'decidedByName', render: (v?: string | null) => v ?? '—' },
          { title: t('common.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={labels} /> },
          {
            title: t('bgr.securityReview'),
            key: 'review',
            render: (_: unknown, r) =>
              !r.securityReviewRequired ? (
                '—'
              ) : r.reviewedAt ? (
                <Tag color="green" title={r.reviewNote ?? undefined}>
                  {t('bgr.reviewedBy', { name: r.reviewedByName ?? '' })}
                </Tag>
              ) : r.reviewOverdue ? (
                <Tag color="red">{t('bgr.reviewOverdue')}</Tag>
              ) : (
                <Tag color="gold">{t('bgr.reviewDue', { at: formatDateTime(r.securityReviewDueAt) })}</Tag>
              ),
          },
          {
            title: t('support.window'),
            key: 'window',
            render: (_: unknown, r) => (r.validFrom ? `${formatDateTime(r.validFrom)} – ${formatDateTime(r.validTo)}` : t('support.hours', { count: r.requestedHours })),
          },
          {
            title: '',
            key: 'actions',
            render: (_: unknown, r) => {
              const a = breakGlassActions(r, me?.operatorId, hasRole(me, R.SECURITY_OFFICER));
              return (
                <Space>
                  {a.decide ? (
                    <>
                      <Button size="small" type="primary" onClick={() => setDeciding({ r, action: 'approve' })}>
                        {t('bgr.approve')}
                      </Button>
                      <Button size="small" onClick={() => setDeciding({ r, action: 'reject' })}>
                        {t('bgr.reject')}
                      </Button>
                    </>
                  ) : null}
                  {a.cancel ? (
                    <ConfirmButton size="small" title={t('bgr.cancelConfirm')} onConfirm={() => run({ kind: 'cancel', id: r.id })}>
                      {t('bgr.cancel')}
                    </ConfirmButton>
                  ) : null}
                  {a.end ? (
                    <ConfirmButton size="small" danger title={t('bgr.endConfirm')} onConfirm={() => run({ kind: 'end', id: r.id })}>
                      {t('bgr.end')}
                    </ConfirmButton>
                  ) : null}
                  {a.review ? (
                    <Button size="small" onClick={() => setDeciding({ r, action: 'review' })}>
                      {t('bgr.review')}
                    </Button>
                  ) : null}
                  {r.status === 'REQUESTED' && !a.decide ? <Tag>{t('bgr.waitingSecond')}</Tag> : null}
                </Space>
              );
            },
          },
        ]}
      />
      {requesting ? <RequestDrawer onClose={() => setRequesting(false)} /> : null}
      <Modal
        open={!!deciding}
        title={
          deciding
            ? t(deciding.action === 'approve' ? 'bgr.approveTitle' : deciding.action === 'review' ? 'bgr.reviewTitle' : 'bgr.rejectTitle', {
                incident: deciding.r.incidentRef,
              })
            : ''
        }
        okText={deciding?.action === 'approve' ? t('bgr.approve') : deciding?.action === 'review' ? t('bgr.review') : t('bgr.reject')}
        okButtonProps={{ danger: deciding?.action === 'approve', loading: cmd.isPending, disabled: deciding?.action === 'review' && !note.trim() }}
        onCancel={() => setDeciding(null)}
        onOk={async () => {
          if (!deciding) return;
          if (await run({ kind: deciding.action, id: deciding.r.id, note })) {
            setDeciding(null);
            setNote('');
          }
        }}
      >
        {deciding ? <p>{deciding.r.reason}</p> : null}
        <Input.TextArea aria-label={t('support.decisionNote')} placeholder={t('support.decisionNote')} rows={2} value={note} onChange={(e) => setNote(e.target.value)} />
      </Modal>
    </div>
  );
}

function RequestDrawer({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const [form] = Form.useForm<BreakGlassRequestBody>();
  const cmd = useBreakGlassCommand();
  const feedback = useFeedback();
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await cmd.mutateAsync({ kind: 'request', body: v });
      feedback.done(t('bgr.requested'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('bgr.request')} onSubmit={() => void submit()} submitting={cmd.isPending} error={cmd.error} submitLabel={t('support.send')}>
      <Form form={form} layout="vertical" initialValues={{ accessMode: 'READ', includesSensitive: false, hours: 1, tenantIds: [] }}>
        <Form.Item name="tenantIds" label={t('bg.tenants')} rules={[{ required: true, type: 'array', min: 1 }]}>
          <TenantSelect mode="multiple" />
        </Form.Item>
        <Form.Item name="incidentRef" label={t('bg.incidentRef')} rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="reason" label={t('support.reason')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item name="accessMode" label={t('support.accessMode')}>
          <Radio.Group options={ACCESS_MODES.map((m) => ({ value: m, label: t(`support.mode.${m}`) }))} />
        </Form.Item>
        <Form.Item name="includesSensitive" label={t('support.includesSensitive')} valuePropName="checked" extra={t('support.includesSensitiveHint')}>
          <Switch />
        </Form.Item>
        <Form.Item name="hours" label={t('support.hoursLabel')} rules={[{ required: true }]} extra={t('support.hoursHint', { max: MAX_BREAK_GLASS_HOURS })}>
          <InputNumber min={1} max={MAX_BREAK_GLASS_HOURS} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
