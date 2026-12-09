import { useState } from 'react';
import { Button, DatePicker, Form, Input, InputNumber, Select, Switch, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useNavigate } from '@tanstack/react-router';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate, TenantSelect } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { CONTENT_NS } from '../i18n';
import { SEVERITIES, type Countdown, type IncidentView, type Severity } from './api';
import { useIncidents, useReportIncident } from './queries';

export const SEVERITY_COLOURS: Record<string, string> = { LOW: 'default', MEDIUM: 'gold', HIGH: 'volcano', CRITICAL: 'red' };

/** The authority-notice clock (72 h from detection): notified, overdue, or the hours left. */
export function AuthorityClock({ view }: { view: Pick<IncidentView, 'countdown' | 'incident'> }) {
  const { t } = useTranslation(CONTENT_NS);
  const c: Countdown = view.countdown;
  if (view.incident.authorityNotifiedAt) return <Tag color="green">{t('inc.authorityDone', { at: formatDateTime(view.incident.authorityNotifiedAt) })}</Tag>;
  if (!view.incident.personalDataBreach || view.incident.status === 'NOT_A_BREACH') return <Tag>{t('inc.noAuthorityNotice')}</Tag>;
  if (c.authorityOverdue) return <Tag color="red">{t('inc.overdue', { hours: Math.abs(c.authorityHoursLeft) })}</Tag>;
  return <Tag color={c.authorityHoursLeft <= 12 ? 'orange' : 'blue'}>{t('inc.hoursLeft', { count: c.authorityHoursLeft })}</Tag>;
}

/** The vendor's breach-incident register (BR-SAAS-084, US-SAAS-045). */
export function IncidentsPage() {
  const { t } = useTranslation(CONTENT_NS);
  const labels = useStatusLabels();
  const navigate = useNavigate();
  const q = useIncidents();
  const [open, setOpen] = useState(false);
  return (
    <div>
      <PageHeader
        title={t('inc.title')}
        subTitle={t('inc.subTitle')}
        extra={
          <RoleGate anyOf={R.SECURITY_OFFICER}>
            <Button type="primary" danger icon={<PlusOutlined />} onClick={() => setOpen(true)}>
              {t('inc.report')}
            </Button>
          </RoleGate>
        }
      />
      <DataTable<IncidentView>
        rowKey={(v) => v.incident.id}
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        onRow={(v) => ({ onClick: () => void navigate({ to: '/platform/incidents/$incidentId', params: { incidentId: v.incident.id } }), style: { cursor: 'pointer' } })}
        columns={[
          { title: t('inc.titleCol'), key: 'title', render: (_: unknown, v) => v.incident.title },
          { title: t('inc.severity'), key: 'sev', render: (_: unknown, v) => <Tag color={SEVERITY_COLOURS[v.incident.severity]}>{t(`inc.severityValue.${v.incident.severity}`)}</Tag> },
          { title: t('common.status'), key: 'status', render: (_: unknown, v) => <StatusTag status={v.incident.status} labels={labels} /> },
          { title: t('inc.detectedAt'), key: 'detected', render: (_: unknown, v) => formatDateTime(v.incident.detectedAt) },
          { title: t('inc.tenants'), key: 'tenants', render: (_: unknown, v) => v.tenants.length },
          { title: t('inc.authorityClock'), key: 'clock', render: (_: unknown, v) => <AuthorityClock view={v} /> },
        ]}
      />
      {open ? <ReportDrawer onClose={() => setOpen(false)} onSaved={(id) => void navigate({ to: '/platform/incidents/$incidentId', params: { incidentId: id } })} /> : null}
    </div>
  );
}

interface ReportForm {
  title: string;
  description?: string;
  severity: Severity;
  personalDataBreach: boolean;
  dataCategories: string[];
  affectedSubjectsEstimate?: number | null;
  detectedAt?: Dayjs | null;
  tenantIds: UUID[];
}

function ReportDrawer({ onClose, onSaved }: { onClose: () => void; onSaved: (id: UUID) => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const [form] = Form.useForm<ReportForm>();
  const report = useReportIncident();
  const feedback = useFeedback();
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      const out = await report.mutateAsync({
        title: v.title,
        description: v.description || null,
        severity: v.severity,
        personalDataBreach: v.personalDataBreach,
        dataCategories: v.dataCategories ?? [],
        affectedSubjectsEstimate: v.affectedSubjectsEstimate ?? null,
        detectedAt: v.detectedAt ? v.detectedAt.toISOString() : null,
        tenantIds: v.tenantIds ?? [],
      });
      feedback.created();
      onClose();
      onSaved(out.incident.id);
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('inc.report')} onSubmit={() => void submit()} submitting={report.isPending} error={report.error}>
      <Form form={form} layout="vertical" initialValues={{ severity: 'HIGH', personalDataBreach: true, dataCategories: [], tenantIds: [] }}>
        <Form.Item name="title" label={t('inc.titleCol')} rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="severity" label={t('inc.severity')} rules={[{ required: true }]}>
          <Select options={SEVERITIES.map((s) => ({ value: s, label: t(`inc.severityValue.${s}`) }))} />
        </Form.Item>
        <Form.Item name="personalDataBreach" label={t('inc.personalDataBreach')} valuePropName="checked" extra={t('inc.personalDataBreachHint')}>
          <Switch />
        </Form.Item>
        <Form.Item name="detectedAt" label={t('inc.detectedAt')} extra={t('inc.detectedAtHint')}>
          <DatePicker showTime format="DD/MM/YYYY HH:mm" />
        </Form.Item>
        <Form.Item name="dataCategories" label={t('inc.dataCategories')}>
          <Select mode="tags" tokenSeparators={[',']} />
        </Form.Item>
        <Form.Item name="affectedSubjectsEstimate" label={t('inc.affectedSubjects')}>
          <InputNumber min={0} />
        </Form.Item>
        <Form.Item name="tenantIds" label={t('inc.tenants')}>
          <TenantSelect mode="multiple" />
        </Form.Item>
        <Form.Item name="description" label={t('inc.description')}>
          <Input.TextArea rows={4} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
