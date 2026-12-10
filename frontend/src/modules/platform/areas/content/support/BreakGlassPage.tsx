import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, Typography } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { TenantSelect, useOperator, useTenantName } from '../shared/operator';
import { CONTENT_NS } from '../i18n';
import { MAX_BREAK_GLASS_HOURS, type AccessEntry } from './api';
import { useBreakGlass } from './queries';

interface BreakGlassForm {
  tenantIds: UUID[];
  incidentRef: string;
  reason: string;
  secondApproverId: UUID;
  secondApproverName?: string;
  period: [Dayjs, Dayjs];
  actionsTaken?: string;
}

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Records a break-glass access after the fact (BR-SAAS-036, manual in P1): the affected tenants, the incident, a
 * second, different vendor approver and at most 4 hours. Route guard: PLATFORM_OPS or SECURITY_OFFICER.
 */
export function BreakGlassPage() {
  const { t } = useTranslation(CONTENT_NS);
  const [form] = Form.useForm<BreakGlassForm>();
  const record = useBreakGlass();
  const feedback = useFeedback();
  const me = useOperator().data;
  const tenantName = useTenantName();
  const [entries, setEntries] = useState<AccessEntry[] | null>(null);
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      const out = await record.mutateAsync({
        tenantIds: v.tenantIds,
        incidentRef: v.incidentRef,
        reason: v.reason,
        secondApproverId: v.secondApproverId.trim(),
        secondApproverName: v.secondApproverName || null,
        startedAt: v.period[0].toISOString(),
        endedAt: v.period[1].toISOString(),
        actionsTaken: v.actionsTaken || null,
      });
      setEntries(out);
      feedback.done(t('bg.recorded'));
      form.resetFields();
    } catch {
      // shown below
    }
  };
  return (
    <div>
      <PageHeader title={t('bg.title')} subTitle={t('bg.subTitle')} />
      <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={t('bg.hint', { hours: MAX_BREAK_GLASS_HOURS })} />
      <Card size="small" style={{ maxWidth: 720 }}>
        {record.error ? <ProblemAlert error={record.error} style={{ marginBottom: 12 }} /> : null}
        <Form form={form} layout="vertical">
          <Form.Item name="tenantIds" label={t('bg.tenants')} rules={[{ required: true, type: 'array', min: 1 }]}>
            <TenantSelect mode="multiple" />
          </Form.Item>
          <Form.Item name="incidentRef" label={t('bg.incidentRef')} rules={[{ required: true, whitespace: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="reason" label={t('support.reason')} rules={[{ required: true, whitespace: true }]}>
            <Input.TextArea rows={2} />
          </Form.Item>
          <Form.Item
            name="secondApproverId"
            label={t('bg.secondApproverId')}
            extra={t('bg.secondApproverHint')}
            rules={[
              { required: true, pattern: UUID_RE, message: t('bg.uuidRule') },
              { validator: async (_, v?: string) => { if (v && me && v.trim().toLowerCase() === me.operatorId.toLowerCase()) throw new Error(t('bg.notYourself')); } },
            ]}
          >
            <Input />
          </Form.Item>
          <Form.Item name="secondApproverName" label={t('bg.secondApproverName')}>
            <Input />
          </Form.Item>
          <Form.Item
            name="period"
            label={t('bg.period')}
            rules={[
              { required: true },
              {
                validator: async (_, p?: [Dayjs, Dayjs]) => {
                  if (p && p[1].diff(p[0], 'minute') > MAX_BREAK_GLASS_HOURS * 60) throw new Error(t('bg.tooLong', { hours: MAX_BREAK_GLASS_HOURS }));
                  if (p && !p[1].isAfter(p[0])) throw new Error(t('bg.endAfterStart'));
                },
              },
            ]}
          >
            <DatePicker.RangePicker showTime format="DD/MM/YYYY HH:mm" />
          </Form.Item>
          <Form.Item name="actionsTaken" label={t('bg.actionsTaken')}>
            <Input.TextArea rows={3} />
          </Form.Item>
          <Button type="primary" danger loading={record.isPending} onClick={() => void submit()}>
            {t('bg.record')}
          </Button>
        </Form>
      </Card>
      {entries ? (
        <Card size="small" title={t('bg.entries')} style={{ marginTop: 16 }}>
          <Typography.Paragraph type="secondary">{t('bg.entriesHint')}</Typography.Paragraph>
          <DataTable<AccessEntry>
            data={entries}
            columns={[
              { title: t('support.tenant'), dataIndex: 'tenantId', render: (id: UUID) => tenantName(id) },
              { title: t('audit.action'), dataIndex: 'action' },
              { title: t('audit.occurredAt'), dataIndex: 'occurredAt', render: (d: string) => formatDateTime(d) },
              { title: t('bg.incidentRef'), dataIndex: 'ticketRef' },
            ]}
          />
        </Card>
      ) : null}
    </div>
  );
}
