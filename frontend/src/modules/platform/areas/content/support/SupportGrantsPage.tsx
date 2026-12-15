import { useState } from 'react';
import { Button, Checkbox, Drawer, Form, Input, InputNumber, Radio, Select, Space, Switch, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ConfirmButton, DataTable, DescriptionList, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate, TenantSelect, useTenantName } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { CONTENT_NS } from '../i18n';
import { ACCESS_MODES, GRANT_MODULES, GRANT_STATUSES, MAX_GRANT_HOURS, isOpenGrant, type GrantRequest, type GrantView } from './api';
import { useEndGrant, useMyGrants, useRequestGrant } from './queries';
import { ImpersonationPanel } from './ImpersonationPanel';

/** The agent's own support grants: request one from a tenant, follow the decision, end or withdraw it (US-SAAS-016). */
export function SupportGrantsPage() {
  const { t } = useTranslation(CONTENT_NS);
  const labels = useStatusLabels();
  const tenantName = useTenantName();
  const feedback = useFeedback();
  const [tenantId, setTenantId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const q = useMyGrants({ tenantId, status });
  const end = useEndGrant();
  const [requesting, setRequesting] = useState(false);
  const [detail, setDetail] = useState<GrantView | null>(null);
  return (
    <div>
      <PageHeader
        title={t('support.grantsTitle')}
        subTitle={t('support.grantsSubTitle')}
        extra={
          <RoleGate anyOf={R.SUPPORT_AGENT}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setRequesting(true)}>
              {t('support.request')}
            </Button>
          </RoleGate>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <TenantSelect aria-label={t('support.tenant')} placeholder={t('support.tenant')} style={{ width: 280 }} value={tenantId} onChange={(v) => setTenantId(v as UUID | undefined)} />
        <Select
          allowClear
          aria-label={t('common.status')}
          placeholder={t('common.status')}
          style={{ width: 180 }}
          value={status}
          onChange={setStatus}
          options={GRANT_STATUSES.map((s) => ({ value: s, label: labels[s] ?? s }))}
        />
      </Space>
      <DataTable<GrantView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        onRow={(g) => ({ onClick: () => setDetail(g), style: { cursor: 'pointer' } })}
        columns={[
          { title: t('support.tenant'), dataIndex: 'tenantId', render: (id: UUID) => tenantName(id) },
          { title: t('support.ticketRef'), dataIndex: 'ticketRef' },
          { title: t('support.modules'), dataIndex: 'modules', render: (m: string[]) => m.map((x) => <Tag key={x}>{t(`support.module.${x}`, { defaultValue: x })}</Tag>) },
          {
            title: t('support.accessMode'),
            dataIndex: 'accessMode',
            render: (m: string, g) => (
              <span>
                {t(`support.mode.${m}`, { defaultValue: m })}
                {g.includesSensitive ? <Tag color="red" style={{ marginLeft: 4 }}>{t('support.sensitive')}</Tag> : null}
              </span>
            ),
          },
          { title: t('common.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={labels} /> },
          { title: t('support.window'), key: 'window', render: (_: unknown, g) => (g.validFrom ? `${formatDateTime(g.validFrom)} – ${formatDateTime(g.validTo)}` : t('support.hours', { count: g.requestedHours })) },
          {
            title: '',
            key: 'actions',
            render: (_: unknown, g) =>
              isOpenGrant(g) ? (
                <RoleGate anyOf={R.SUPPORT_AGENT}>
                  <span onClick={(e) => e.stopPropagation()}>
                    <ConfirmButton
                      size="small"
                      danger
                      title={g.status === 'REQUESTED' ? t('support.withdrawConfirm') : t('support.endConfirm')}
                      onConfirm={async () => {
                        try {
                          await end.mutateAsync({ tenantId: g.tenantId, id: g.id });
                          feedback.done();
                        } catch (e) {
                          feedback.failed(e);
                        }
                      }}
                    >
                      {g.status === 'REQUESTED' ? t('support.withdraw') : t('support.end')}
                    </ConfirmButton>
                  </span>
                </RoleGate>
              ) : null,
          },
        ]}
      />
      {requesting ? <RequestDrawer onClose={() => setRequesting(false)} /> : null}
      <Drawer open={!!detail} onClose={() => setDetail(null)} title={detail?.ticketRef} width={640}>
        {detail ? (
          <DescriptionList
            column={1}
            items={[
              { label: t('support.tenant'), value: tenantName(detail.tenantId) },
              { label: t('common.status'), value: <StatusTag status={detail.status} labels={labels} /> },
              { label: t('support.reason'), value: detail.reason },
              { label: t('support.requestedAt'), value: formatDateTime(detail.createdAt) },
              { label: t('support.decidedAt'), value: detail.decidedAt ? formatDateTime(detail.decidedAt) : null },
              { label: t('support.decisionNote'), value: detail.decisionNote },
              { label: t('support.window'), value: detail.validFrom ? `${formatDateTime(detail.validFrom)} – ${formatDateTime(detail.validTo)}` : null },
              { label: t('support.firstUsedAt'), value: detail.firstUsedAt ? formatDateTime(detail.firstUsedAt) : null },
              { label: t('support.endedAt'), value: detail.endedAt ? formatDateTime(detail.endedAt) : null },
              { label: t('support.endReason'), value: detail.endReason ? t(`support.endReasonValue.${detail.endReason}`, { defaultValue: detail.endReason }) : null },
              {
                label: t('support.sessionSummary'),
                value: detail.sessionSummary ? <pre style={{ margin: 0, whiteSpace: 'pre-wrap' }}>{JSON.stringify(detail.sessionSummary, null, 2)}</pre> : null,
              },
              { label: t('imp.allowed'), value: detail.allowsImpersonation ? t('imp.yes') : t('imp.no') },
            ]}
          />
        ) : null}
        {detail ? <ImpersonationPanel grant={detail} /> : null}
      </Drawer>
    </div>
  );
}

function RequestDrawer({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const [form] = Form.useForm<GrantRequest>();
  const request = useRequestGrant();
  const feedback = useFeedback();
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      const g = await request.mutateAsync(v);
      if (g.status === 'REJECTED') feedback.failed(new Error(t('support.requestRejected')));
      else feedback.done(t('support.requested'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('support.request')} onSubmit={() => void submit()} submitting={request.isPending} error={request.error} submitLabel={t('support.send')}>
      <Form form={form} layout="vertical" initialValues={{ accessMode: 'READ', includesSensitive: false, allowsImpersonation: false, hours: 8, modules: [] }}>
        <Form.Item name="tenantId" label={t('support.tenant')} rules={[{ required: true }]}>
          <TenantSelect />
        </Form.Item>
        <Form.Item name="ticketRef" label={t('support.ticketRef')} rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="modules" label={t('support.modules')} rules={[{ required: true, type: 'array', min: 1 }]}>
          <Checkbox.Group options={GRANT_MODULES.map((m) => ({ value: m, label: t(`support.module.${m}`) }))} />
        </Form.Item>
        <Form.Item name="accessMode" label={t('support.accessMode')}>
          <Radio.Group options={ACCESS_MODES.map((m) => ({ value: m, label: t(`support.mode.${m}`) }))} />
        </Form.Item>
        <Form.Item name="includesSensitive" label={t('support.includesSensitive')} valuePropName="checked" extra={t('support.includesSensitiveHint')}>
          <Switch />
        </Form.Item>
        <Form.Item name="allowsImpersonation" label={t('imp.ask')} valuePropName="checked" extra={t('imp.askHint')}>
          <Switch />
        </Form.Item>
        <Form.Item name="hours" label={t('support.hoursLabel')} rules={[{ required: true }]} extra={t('support.hoursHint', { max: MAX_GRANT_HOURS })}>
          <InputNumber min={1} max={MAX_GRANT_HOURS} />
        </Form.Item>
        <Form.Item name="reason" label={t('support.reason')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
