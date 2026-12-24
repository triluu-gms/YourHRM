import { useState } from 'react';
import { Button, Card, DatePicker, Empty, Form, List, Space, Tabs, Tag, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate } from '@/shared/format';
import { ATT_NS, EmployeeSelect } from '../../common';
import { AttendancePermissions as P } from '../../permissions';
import type { OvertimeDetectionView, OvertimeOutcome, OvertimeRequestView, OvertimeResultView } from './api';
import { useCreateOvertime, useOvertimeCapWarnings, useOvertimeDetections, useOvertimeRequests, useOvertimeResults } from './queries';
import {
  CapWarningsTag,
  CategoryLabel,
  CompChoiceTag,
  CreateOvertimeDrawer,
  FindingsList,
  formatTime,
  NS,
  OvertimeStatusTag,
  SourceTag,
  useHours,
  useMonthRange,
} from './components';

/**
 * `/attendance/overtime-requests?employmentId=…`: an employee's overtime requests and paid results in a date range,
 * the create drawer (single or group request) and the outcome of the last create.
 */
export function OvertimeRequestsPage({
  employmentId,
  onEmploymentChange,
}: {
  employmentId?: UUID;
  onEmploymentChange: (employmentId: UUID | undefined) => void;
}) {
  const { t } = useTranslation(NS);
  const { t: ta } = useTranslation(ATT_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const hours = useHours();
  const { range, setRange, params } = useMonthRange();
  const requests = useOvertimeRequests(employmentId, params);
  const results = useOvertimeResults(employmentId, params);
  // Dev3 ta-p2 (BR-ATT-043): detected overtime nobody has confirmed yet, and what detection found per day
  const detections = useOvertimeDetections(employmentId, params);
  const awaiting = (requests.data ?? []).filter((r) => r.source === 'DETECTED' && r.status === 'DRAFT' && !r.employeeConsent);
  // Dev3 ta-p2-r2 (D-ta-dev3-05): what the caps would say if each detected draft were confirmed now
  const capWarnings = useOvertimeCapWarnings(employmentId, params, awaiting.length > 0);
  const capOf = (id: UUID) => capWarnings.data?.find((w) => w.requestId === id);
  // end Dev3 ta-p2-r2
  const create = useCreateOvertime();
  const [drawer, setDrawer] = useState(false);
  const [outcomes, setOutcomes] = useState<OvertimeOutcome[] | null>(null);

  const requestColumns = [
    { title: t('field.workDate'), dataIndex: 'workDate', render: (d: string) => formatDate(d) },
    {
      title: t('field.time'),
      key: 'time',
      render: (_: unknown, r: OvertimeRequestView) => `${formatTime(r.plannedStartAt)} – ${formatTime(r.plannedEndAt)}`,
    },
    { title: t('field.plannedHours'), dataIndex: 'plannedMinutes', render: (m: number) => hours(m) },
    { title: t('field.status'), dataIndex: 'status', render: (s: string) => <OvertimeStatusTag status={s} /> },
    { title: t('field.source'), dataIndex: 'source', render: (s?: string | null) => <SourceTag source={s} /> },
    { title: t('field.compChoice'), dataIndex: 'compChoice', render: (c?: string | null) => <CompChoiceTag choice={c} /> },
    {
      title: t('field.consent'),
      key: 'consent',
      render: (_: unknown, r: OvertimeRequestView) =>
        r.employeeConsent ? (
          <Tag color="green">{r.consentMethod ? t(`consentMethod.${r.consentMethod}`) : tc('common.yes')}</Tag>
        ) : (
          <Tag>{tc('common.no')}</Tag>
        ),
    },
    {
      title: t('field.protectedWorker'),
      dataIndex: 'protectedWorker',
      render: (v: boolean) => (v ? <Tag color="purple">{t('field.protectedWorker')}</Tag> : null),
    },
    { title: t('field.capOverride'), dataIndex: 'capOverride', render: (v: boolean) => (v ? <Tag color="orange">{t('field.capOverride')}</Tag> : null) },
    { title: t('field.reason'), dataIndex: 'reason' },
    {
      title: tc('field.actions'),
      key: 'actions',
      render: (_: unknown, r: OvertimeRequestView) => (
        <Link to="/attendance/overtime-requests/$requestId" params={{ requestId: r.id }}>
          {t('requests.open')}
        </Link>
      ),
    },
  ];

  // Dev3 ta-p2-r2 (D-ta-dev3-05)
  const awaitingColumns = [
    ...requestColumns.slice(0, -1),
    {
      title: t('capWarnings.column'),
      key: 'capWarnings',
      render: (_: unknown, r: OvertimeRequestView) => <CapWarningsTag warnings={capOf(r.id)} />,
    },
    ...requestColumns.slice(-1),
  ];
  // end Dev3 ta-p2-r2

  const detectionColumns = [
    { title: t('field.workDate'), dataIndex: 'workDate', render: (d: string) => formatDate(d) },
    { title: t('detected.mode'), dataIndex: 'mode', render: (m: string) => t(`detected.MODE_${m}`, { defaultValue: m }) },
    { title: t('detected.uncovered'), dataIndex: 'uncoveredMin', render: (m: number) => hours(m) },
    { title: t('detected.counted'), dataIndex: 'countedMin', render: (m: number) => hours(m) },
    { title: t('detected.auto'), dataIndex: 'autoApprovedMin', render: (m: number) => hours(m) },
    { title: t('detected.pendingConfirm'), dataIndex: 'pendingConfirmMin', render: (m: number) => hours(m) },
  ];

  const resultColumns = [
    { title: t('field.workDate'), dataIndex: 'workDate', render: (d: string) => formatDate(d) },
    { title: t('field.category'), dataIndex: 'otCategory', render: (c: string) => <CategoryLabel code={c} /> },
    { title: t('field.actual'), dataIndex: 'actualMinutes', render: (m: number) => hours(m) },
    { title: t('field.approved'), dataIndex: 'approvedMinutes', render: (m: number) => hours(m) },
    { title: t('field.paid'), dataIndex: 'paidMinutes', render: (m: number) => hours(m) },
    { title: t('field.precededByDayOt'), dataIndex: 'precededByDayOt', render: (v: boolean) => (v ? tc('common.yes') : '') },
    { title: t('field.calcVersion'), dataIndex: 'calcVersion' },
  ];

  return (
    <div>
      <PageHeader
        title={t('requests.title')}
        subTitle={t('requests.subTitle')}
        extra={
          <PermissionGate anyOf={P.OVERTIME_REQUEST}>
            <Button
              type="primary"
              onClick={() => {
                create.reset();
                setDrawer(true);
              }}
            >
              {t('requests.create')}
            </Button>
          </PermissionGate>
        }
      />

      <Card size="small" style={{ marginBottom: 16 }}>
        <Form layout="inline">
          <Form.Item label={ta('common.employee')}>
            <EmployeeSelect
              style={{ minWidth: 320 }}
              aria-label={ta('common.employee')}
              value={employmentId}
              onChange={(v) => onEmploymentChange(v ?? undefined)}
            />
          </Form.Item>
          <Form.Item label={t('requests.range')}>
            <DatePicker.RangePicker
              format={DATE_FORMAT}
              allowClear={false}
              value={range}
              onChange={(v) => {
                if (v?.[0] && v[1]) setRange([v[0], v[1]]);
              }}
            />
          </Form.Item>
        </Form>
      </Card>

      {outcomes ? (
        <Card size="small" title={t('requests.outcomesTitle')} style={{ marginBottom: 16 }} extra={<Button size="small" onClick={() => setOutcomes(null)}>{tc('action.close')}</Button>}>
          <List
            dataSource={outcomes}
            renderItem={(o) => (
              <List.Item>
                <Space direction="vertical" style={{ width: '100%' }}>
                  <Space wrap>
                    <Link to="/attendance/overtime-requests/$requestId" params={{ requestId: o.request.id }}>
                      {formatDate(o.request.workDate)} {formatTime(o.request.plannedStartAt)} – {formatTime(o.request.plannedEndAt)}
                    </Link>
                    <OvertimeStatusTag status={o.request.status} />
                    <Tag color={o.submitted ? 'green' : 'default'}>{o.submitted ? t('requests.outcomeSubmitted') : t('requests.outcomeDraft')}</Tag>
                  </Space>
                  <FindingsList findings={o.findings} />
                </Space>
              </List.Item>
            )}
          />
        </Card>
      ) : null}

      {!employmentId ? (
        <Empty description={ta('common.selectEmployeeFirst')} />
      ) : (
        <Tabs
          items={[
            {
              key: 'requests',
              label: t('requests.tabRequests'),
              children: <DataTable<OvertimeRequestView> data={requests.data} isLoading={requests.isLoading} error={requests.error} columns={requestColumns} />,
            },
            {
              key: 'detected',
              label: `${t('detected.title')} (${awaiting.length})`,
              children: (
                <Space direction="vertical" style={{ width: '100%' }}>
                  <Typography.Text type="secondary">{t('detected.hint')}</Typography.Text>
                  {awaiting.length === 0 && !requests.isLoading ? (
                    <Empty description={t('detected.empty')} />
                  ) : (
                    <DataTable<OvertimeRequestView> data={awaiting} isLoading={requests.isLoading} error={requests.error} columns={awaitingColumns} />
                  )}
                  <Typography.Title level={5}>{t('detected.daysTitle')}</Typography.Title>
                  <DataTable<OvertimeDetectionView>
                    data={detections.data}
                    isLoading={detections.isLoading}
                    error={detections.error}
                    columns={detectionColumns}
                  />
                </Space>
              ),
            },
            {
              key: 'results',
              label: t('requests.tabResults'),
              children: <DataTable<OvertimeResultView> data={results.data} isLoading={results.isLoading} error={results.error} columns={resultColumns} />,
            },
          ]}
        />
      )}

      <CreateOvertimeDrawer
        open={drawer}
        employmentId={employmentId}
        onClose={() => setDrawer(false)}
        pending={create.isPending}
        error={create.error}
        submit={async (body) => {
          const out = await create.mutateAsync(body);
          setOutcomes(out);
          fb.done(t('requests.created', { count: out.length }));
          return out;
        }}
      />
    </div>
  );
}
