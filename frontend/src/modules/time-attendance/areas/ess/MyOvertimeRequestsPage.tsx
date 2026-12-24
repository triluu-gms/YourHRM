import { useState } from 'react';
import { Alert, App, Button, DatePicker, Form, Input, Modal, Popconfirm, Space, Tag, Tooltip } from 'antd';
import { CheckOutlined, CloseOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { DataTable, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import { CapWarningsTag, CompChoiceSelector, NS as OVERTIME_NS, formatTime, SourceTag } from '../overtime/components';
import { useOvertimeCapWarnings } from '../overtime/queries';
import type { MyOvertimeRequest } from './requestsApi';
import { useConsentOvertime, useDeclineOvertime, useMyOvertimeRequests } from './requestsQueries';
import { useEmploymentChoice } from './queries';
import { RegisterOvertimeDrawer } from './RegisterOvertimeDrawer';
import { EssFrame, hours, iso } from './shared';
import { ESS_REQUESTS_NS } from './requestsI18n';

const awaitingConsent = (r: MyOvertimeRequest) => r.status === 'DRAFT' && !r.employeeConsent;

/**
 * "My overtime requests" (BR-ATT-040; BRD review 2026-12-07 Q5): the employee registers overtime (with their consent)
 * and confirms or declines overtime a manager planned for them. Caps and other checks are the HR path's.
 */
export function MyOvertimeRequestsPage() {
  const { t } = useTranslation(ESS_REQUESTS_NS);
  const { t: to } = useTranslation(OVERTIME_NS);
  const fb = useFeedback();
  const { message } = App.useApp();
  const choice = useEmploymentChoice();
  const canRegister = usePermission(P.OVERTIME_REQUEST);
  const canConsent = usePermission(P.OVERTIME_CONSENT);
  const [range, setRange] = useState<[Dayjs, Dayjs]>(() => [dayjs().subtract(14, 'day'), dayjs().add(45, 'day')]);
  const [registering, setRegistering] = useState(false);
  const [declining, setDeclining] = useState<MyOvertimeRequest | null>(null);
  const q = useMyOvertimeRequests({ employmentId: choice.employmentId, from: iso(range[0]), to: iso(range[1]) }, choice.ready);
  const consent = useConsentOvertime();
  const rows = q.data ?? [];
  const waiting = rows.filter(awaitingConsent);
  // Dev3 ta-p2-r2 (D-ta-dev3-05): what the caps would say about my detected drafts before I confirm them
  const detectedDrafts = rows.some((r) => r.source === 'DETECTED' && r.status === 'DRAFT');
  const capWarnings = useOvertimeCapWarnings(
    choice.employmentId,
    { from: iso(range[0]), to: iso(range[1]) },
    choice.ready && detectedDrafts,
    true,
  );
  // end Dev3 ta-p2-r2
  const timeOf = (r: MyOvertimeRequest) => `${formatTime(r.plannedStartAt)} – ${formatTime(r.plannedEndAt)}`;

  const giveConsent = async (r: MyOvertimeRequest) => {
    try {
      const o = await consent.mutateAsync(r.id);
      if (o.submitted) {
        fb.done(t('overtime.consented'));
      } else {
        const reasons = o.findings
          .filter((f) => f.severity === 'BLOCK')
          .map((f) => to(`finding.${f.code}`, { defaultValue: f.message }))
          .join(' ');
        message.warning(t('overtime.consentedNotSent', { reasons }));
      }
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <EssFrame
      title={t('overtime.title')}
      subTitle={t('overtime.intro')}
      extra={
        canRegister ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setRegistering(true)}>
            {t('overtime.register')}
          </Button>
        ) : null
      }
      controls={
        <DatePicker.RangePicker
          aria-label={t('overtime.range')}
          format={DATE_FORMAT}
          allowClear={false}
          value={range}
          onChange={(v) => {
            if (v?.[0] && v[1]) setRange([v[0], v[1]]);
          }}
        />
      }
    >
      {waiting.length > 0 ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('overtime.awaiting', { count: waiting.length })}
          description={t('overtime.awaitingHelp')}
        />
      ) : null}
      <DataTable<MyOvertimeRequest>
        size="small"
        rowKey="id"
        data={rows}
        isLoading={q.isFetching}
        error={q.error}
        columns={[
          { title: t('overtime.workDate'), dataIndex: 'workDate', render: (v: string) => formatDate(v) },
          { title: t('overtime.time'), key: 'time', render: (_, r) => timeOf(r) },
          { title: t('overtime.hours'), dataIndex: 'plannedMinutes', align: 'right', render: (v: number) => hours(v) },
          { title: t('overtime.reason'), dataIndex: 'reason', render: (v: string | null) => v ?? '' },
          // Dev3 ta-p2 (BR-ATT-043 / 050): detected overtime and my choice of pay or time off
          { title: to('field.source'), dataIndex: 'source', render: (v?: string | null) => <SourceTag source={v} /> },
          {
            title: to('field.compChoice'),
            key: 'compChoice',
            render: (_, r) => <CompChoiceSelector request={r} self editable={canConsent} />,
          },
          // Dev3 ta-p2-r2 (D-ta-dev3-05)
          {
            title: to('capWarnings.column'),
            key: 'capWarnings',
            render: (_, r) => <CapWarningsTag warnings={capWarnings.data?.find((w) => w.requestId === r.id)} />,
          },
          {
            title: t('overtime.consent'),
            key: 'consent',
            render: (_, r) =>
              r.employeeConsent ? (
                <Tooltip title={r.consentAt ? formatDate(r.consentAt) : undefined}>
                  <Tag color="green">
                    {t('overtime.consentGiven', { method: t(`overtime.consentMethods.${r.consentMethod ?? 'ESS'}`, { defaultValue: r.consentMethod ?? '' }) })}
                  </Tag>
                </Tooltip>
              ) : (
                <Tag color="orange">{t('overtime.consentMissing')}</Tag>
              ),
          },
          {
            title: t('overtime.status'),
            key: 'status',
            render: (_, r) => (
              <StatusTag
                status={r.status}
                labels={{ [r.status]: t(`overtime.statuses.${r.status}`, { defaultValue: r.status }) }}
              />
            ),
          },
          {
            title: t('overtime.actions'),
            key: 'actions',
            render: (_, r) =>
              canConsent && awaitingConsent(r) ? (
                <Space size={4}>
                  <Popconfirm
                    title={t('overtime.consentConfirm', { date: formatDate(r.workDate), time: timeOf(r) })}
                    onConfirm={() => void giveConsent(r)}
                  >
                    <Button size="small" type="primary" icon={<CheckOutlined />} loading={consent.isPending && consent.variables === r.id}>
                      {t('overtime.consentAction')}
                    </Button>
                  </Popconfirm>
                  <Button size="small" danger icon={<CloseOutlined />} onClick={() => setDeclining(r)}>
                    {t('overtime.declineAction')}
                  </Button>
                </Space>
              ) : null,
          },
        ]}
      />
      <RegisterOvertimeDrawer open={registering} onClose={() => setRegistering(false)} employmentId={choice.employmentId} />
      <DeclineModal request={declining} onClose={() => setDeclining(null)} />
    </EssFrame>
  );
}

function DeclineModal({ request, onClose }: { request: MyOvertimeRequest | null; onClose: () => void }) {
  const { t } = useTranslation(ESS_REQUESTS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ reason?: string }>();
  const decline = useDeclineOvertime();
  return (
    <Modal
      open={request !== null}
      title={request ? t('overtime.declineTitle', { date: formatDate(request.workDate) }) : null}
      okText={t('overtime.declineAction')}
      okButtonProps={{ danger: true, loading: decline.isPending }}
      onCancel={onClose}
      destroyOnHidden
      onOk={async () => {
        if (!request) return;
        try {
          await decline.mutateAsync({ id: request.id, reason: form.getFieldValue('reason')?.trim() || undefined });
          fb.done(t('overtime.declined'));
          form.resetFields();
          onClose();
        } catch (e) {
          fb.failed(e);
        }
      }}
    >
      <Form form={form} layout="vertical" preserve={false}>
        <Form.Item name="reason" label={t('overtime.declineReason')}>
          <Input.TextArea rows={3} maxLength={1000} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
