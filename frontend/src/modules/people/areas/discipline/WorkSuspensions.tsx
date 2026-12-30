import { useState } from 'react';
import { Alert, Button, Card, Checkbox, DatePicker, Form, Input, Select, Space } from 'antd';
import { Link } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, useFeedback, usePaging } from '@/shared/components';
import { DATE_FORMAT, formatDate } from '@/shared/format';
import { EmployeeSelect, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { SUSPENSION_OUTCOMES, SUSPENSION_STATUSES, type SuspensionOutcome, type SuspensionStatus, type SuspensionView } from './api';
import { DisciplineStatusTag, ReasonDrawer, SignatoryFields } from './components';
import { DISCIPLINE_NS } from './i18n';
import { useSuspensionActions, useSuspensionList, useSuspensions } from './queries';

interface SuspendForm {
  fromDate: Dayjs;
  toDate: Dayjs;
  specialCase: boolean;
  specialReason?: string;
  reason: string;
  signatoryName?: string;
  signatoryTitle?: string;
}

/**
 * Work suspensions during the investigation (BR-PPL-082, art. 128): at most 15 days (90 in a special case), the salary
 * advance from the legal parameter; a WORK_SUSPENSION decision is issued at once. With `caseId` only the suspensions of
 * that case are listed and a new one is linked to it.
 */
export function WorkSuspensionsCard({ employmentId, caseId, defaultReason }: { employmentId: UUID; caseId?: UUID; defaultReason?: string | null }) {
  const { t } = useTranslation(DISCIPLINE_NS);
  const fb = useFeedback();
  const q = useSuspensions(employmentId);
  const { create, end, cancel } = useSuspensionActions();
  const [adding, setAdding] = useState(false);
  const [ending, setEnding] = useState<SuspensionView | null>(null);
  const [cancelling, setCancelling] = useState<SuspensionView | null>(null);
  const [form] = Form.useForm<SuspendForm>();
  const [endForm] = Form.useForm<{ endedOn?: Dayjs; outcome: SuspensionOutcome }>();
  const special = Form.useWatch('specialCase', form);
  const rows = (q.data ?? []).filter((s) => !caseId || s.caseId === caseId);

  const submit = async () => {
    const v = await form.validateFields();
    try {
      await create.mutateAsync({
        employmentId,
        caseId: caseId ?? null,
        fromDate: toIsoDate(v.fromDate)!,
        toDate: toIsoDate(v.toDate)!,
        specialCase: !!v.specialCase,
        specialReason: v.specialCase ? v.specialReason?.trim() || null : null,
        reason: v.reason.trim(),
        signatoryName: v.signatoryName || null,
        signatoryTitle: v.signatoryTitle || null,
      });
      fb.created();
      setAdding(false);
    } catch {
      /* shown in the drawer */
    }
  };
  const submitEnd = async () => {
    if (!ending) return;
    const v = await endForm.validateFields();
    try {
      await end.mutateAsync({ id: ending.id, endedOn: toIsoDate(v.endedOn) ?? null, outcome: v.outcome, version: ending.version });
      fb.saved();
      setEnding(null);
    } catch {
      /* shown in the drawer */
    }
  };
  const onCancel = async (reason: string) => {
    if (!cancelling) return;
    try {
      await cancel.mutateAsync({ id: cancelling.id, reason, version: cancelling.version });
      fb.saved();
      setCancelling(null);
    } catch {
      /* shown in the drawer */
    }
  };

  return (
    <Card
      size="small"
      title={t('suspension.title')}
      extra={
        <PermissionGate anyOf={P.DISCIPLINE_UPDATE}>
          <Button size="small" onClick={() => setAdding(true)}>
            {t('suspension.new')}
          </Button>
        </PermissionGate>
      }
    >
      <DataTable<SuspensionView>
        data={rows}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('suspension.empty') }}
        columns={[
          { title: t('suspension.period'), key: 'period', render: (_, s) => `${formatDate(s.fromDate)} – ${formatDate(s.toDate)}` },
          { title: t('suspension.days'), dataIndex: 'days', align: 'right' },
          { title: t('suspension.special'), dataIndex: 'specialCase', render: (v: boolean, s) => (v ? s.specialReason || t('yes') : '') },
          { title: t('suspension.advancePct'), dataIndex: 'advancePct', align: 'right', render: (v?: number | null) => (v != null ? `${v}%` : '') },
          { title: t('suspension.reason'), dataIndex: 'reason' },
          {
            title: t('field.decisionNo'),
            key: 'decision',
            render: (_, s) =>
              s.decisionId ? (
                <Link to="/people/decisions/$decisionId" params={{ decisionId: s.decisionId }}>
                  {s.decisionNo ?? t('open')}
                </Link>
              ) : (
                s.decisionNo
              ),
          },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <DisciplineStatusTag status={v} /> },
          { title: t('suspension.outcome'), key: 'outcome', render: (_, s) => (s.outcome ? t(`outcome.${s.outcome}`) : s.cancelReason ?? '') },
          {
            key: 'actions',
            render: (_, s) =>
              s.status === 'ACTIVE' ? (
                <PermissionGate anyOf={P.DISCIPLINE_UPDATE}>
                  <Space size="small">
                    <Button size="small" onClick={() => setEnding(s)}>
                      {t('suspension.end')}
                    </Button>
                    <Button size="small" danger onClick={() => setCancelling(s)}>
                      {t('suspension.cancel')}
                    </Button>
                  </Space>
                </PermissionGate>
              ) : null,
          },
        ]}
      />

      <FormDrawer
        open={adding}
        onClose={() => setAdding(false)}
        title={t('suspension.new')}
        onSubmit={() => void submit()}
        submitting={create.isPending}
        error={create.error}
      >
        <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('suspension.hint')} />
        <Form form={form} layout="vertical" initialValues={{ specialCase: false, fromDate: dayjs(), reason: defaultReason ?? undefined }}>
          <Space size="middle" wrap>
            <Form.Item name="fromDate" label={t('suspension.from')} rules={[{ required: true }]}>
              <DatePicker format={DATE_FORMAT} />
            </Form.Item>
            <Form.Item
              name="toDate"
              label={t('suspension.to')}
              dependencies={['fromDate']}
              rules={[
                { required: true },
                ({ getFieldValue }) => ({
                  validator: (_, v?: Dayjs) =>
                    !v || !getFieldValue('fromDate') || !v.isBefore(getFieldValue('fromDate'), 'day')
                      ? Promise.resolve()
                      : Promise.reject(new Error(t('suspension.toBeforeFrom'))),
                }),
              ]}
            >
              <DatePicker format={DATE_FORMAT} />
            </Form.Item>
          </Space>
          <Form.Item name="reason" label={t('suspension.reason')} rules={[{ required: true, whitespace: true }]}>
            <Input.TextArea rows={2} />
          </Form.Item>
          <Form.Item name="specialCase" valuePropName="checked">
            <Checkbox>{t('suspension.specialCase')}</Checkbox>
          </Form.Item>
          {special ? (
            <Form.Item name="specialReason" label={t('suspension.specialReason')} rules={[{ required: true, whitespace: true }]}>
              <Input />
            </Form.Item>
          ) : null}
          <SignatoryFields />
        </Form>
      </FormDrawer>

      <ReasonDrawer
        open={!!cancelling}
        title={t('suspension.cancel')}
        label={t('field.cancelReason')}
        hint={t('suspension.confirmCancel')}
        onClose={() => setCancelling(null)}
        onSubmit={(r) => void onCancel(r)}
        submitting={cancel.isPending}
        error={cancel.error}
      />

      <FormDrawer
        open={!!ending}
        onClose={() => setEnding(null)}
        title={t('suspension.end')}
        onSubmit={() => void submitEnd()}
        submitting={end.isPending}
        error={end.error}
      >
        <Form form={endForm} layout="vertical" initialValues={{ endedOn: dayjs() }}>
          <Form.Item name="endedOn" label={t('suspension.endedOn')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="outcome" label={t('suspension.outcome')} rules={[{ required: true }]}>
            <Select aria-label={t('suspension.outcome')} options={SUSPENSION_OUTCOMES.map((o) => ({ value: o, label: t(`outcome.${o}`) }))} />
          </Form.Item>
          <p>{t('suspension.outcomeHint')}</p>
        </Form>
      </FormDrawer>
    </Card>
  );
}

/**
 * Work suspensions in the caller's scope (BR-PPL-082), tenant-wide with the employee, filtered by status / employee and
 * paged (P2C Dev8, gap 1). Ending or cancelling a suspension stays on its discipline case.
 */
export function WorkSuspensionsPage() {
  const { t } = useTranslation(DISCIPLINE_NS);
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<SuspensionStatus | undefined>();
  const paging = usePaging(20);
  const q = useSuspensionList({ employmentId, status, page: paging.page, size: paging.size });
  return (
    <div>
      <PageHeader title={t('suspension.title')}>
        <Space wrap>
          <EmployeeSelect
            aria-label={t('field.employee')}
            style={{ width: 320 }}
            allowClear
            value={employmentId}
            onChange={(v?: UUID) => {
              setEmploymentId(v);
              paging.reset();
            }}
          />
          <Select<SuspensionStatus>
            aria-label={t('field.status')}
            allowClear
            placeholder={t('allStatuses')}
            style={{ width: 200 }}
            value={status}
            onChange={(v) => {
              setStatus(v);
              paging.reset();
            }}
            options={SUSPENSION_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
          />
        </Space>
      </PageHeader>
      <DataTable<SuspensionView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        paging={paging}
        locale={{ emptyText: t('suspension.empty') }}
        columns={[
          {
            title: t('field.employee'),
            key: 'employee',
            render: (_, s) => (
              <Link to="/people/employees/$employmentId" params={{ employmentId: s.employmentId }}>
                {s.employeeNo} · {s.employeeName}
              </Link>
            ),
          },
          { title: t('suspension.period'), key: 'period', render: (_, s) => `${formatDate(s.fromDate)} – ${formatDate(s.toDate)}` },
          { title: t('suspension.days'), dataIndex: 'days', align: 'right' },
          { title: t('suspension.reason'), dataIndex: 'reason', ellipsis: true },
          { title: t('field.decisionNo'), dataIndex: 'decisionNo' },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <DisciplineStatusTag status={v} /> },
          { title: t('suspension.outcome'), key: 'outcome', render: (_, s) => (s.outcome ? t(`outcome.${s.outcome}`) : s.cancelReason ?? '') },
          {
            key: 'case',
            render: (_, s) =>
              s.caseId ? (
                <Link to="/people/discipline/$caseId" params={{ caseId: s.caseId }}>
                  {t('suspension.openCase')}
                </Link>
              ) : null,
          },
        ]}
      />
    </div>
  );
}
