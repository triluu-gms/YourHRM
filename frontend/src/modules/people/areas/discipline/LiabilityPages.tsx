import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, Result, Select, Skeleton, Space } from 'antd';
import { Link, useNavigate } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { Page, UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, DescriptionList, FormDrawer, MoneyInput, PageHeader, ProblemAlert, useFeedback, usePaging } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatMoney } from '@/shared/format';
import { EmployeeSelect, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { LIABILITY_STATUSES, type Instalment, type LiabilityStatus, type LiabilityView } from './api';
import { DisciplineStatusTag, ReasonDrawer, SignatoryFields } from './components';
import { DISCIPLINE_NS } from './i18n';
import { useLiability, useLiabilityActions, useLiabilityList } from './queries';

const month = (d?: string | null) => (d ? dayjs(d).format('MM/YYYY') : '');

interface LiabilityForm {
  employmentId: UUID;
  incidentDate: Dayjs;
  description: string;
  damageAmount: number;
  compensationAmount: number;
  monthlyAmount: number;
  firstPayMonth: Dayjs;
}

/**
 * Records a material liability (BR-PPL-083, art. 129): damage, compensation (≤ damage) and the monthly deduction plan.
 * `employmentId` fixed = the employee is known (a case or the list's selection).
 */
export function LiabilityDrawer({
  open,
  onClose,
  employmentId,
  disciplineCaseId,
  onCreated,
}: {
  open: boolean;
  onClose: () => void;
  employmentId?: UUID;
  disciplineCaseId?: UUID;
  onCreated?: (l: LiabilityView) => void;
}) {
  const { t } = useTranslation(DISCIPLINE_NS);
  const fb = useFeedback();
  const { create } = useLiabilityActions();
  const [form] = Form.useForm<LiabilityForm>();
  const submit = async () => {
    const v = await form.validateFields();
    try {
      const l = await create.mutateAsync({
        employmentId: employmentId ?? v.employmentId,
        disciplineCaseId: disciplineCaseId ?? null,
        incidentDate: toIsoDate(v.incidentDate)!,
        description: v.description.trim(),
        damageAmount: v.damageAmount,
        compensationAmount: v.compensationAmount,
        monthlyAmount: v.monthlyAmount,
        firstPayMonth: toIsoDate(v.firstPayMonth.startOf('month'))!,
      });
      fb.created();
      onClose();
      onCreated?.(l);
    } catch {
      /* shown in the drawer */
    }
  };
  return (
    <FormDrawer open={open} onClose={onClose} title={t('liability.new')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('liability.hint')} />
      <Form form={form} layout="vertical" initialValues={{ employmentId, firstPayMonth: dayjs().add(1, 'month') }}>
        {employmentId ? null : (
          <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true }]}>
            <EmployeeSelect aria-label={t('field.employee')} />
          </Form.Item>
        )}
        <Form.Item name="incidentDate" label={t('liability.incidentDate')} rules={[{ required: true }]}>
          <DatePicker format={DATE_FORMAT} disabledDate={(d) => d.isAfter(dayjs(), 'day')} />
        </Form.Item>
        <Form.Item name="description" label={t('field.description')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item name="damageAmount" label={t('liability.damage')} rules={[{ required: true }]}>
          <MoneyInput min={1} />
        </Form.Item>
        <Form.Item
          name="compensationAmount"
          label={t('liability.compensation')}
          dependencies={['damageAmount']}
          rules={[
            { required: true },
            ({ getFieldValue }) => ({
              validator: (_, v?: number) =>
                v == null || getFieldValue('damageAmount') == null || v <= getFieldValue('damageAmount')
                  ? Promise.resolve()
                  : Promise.reject(new Error(t('errors.compensation-above-damage'))),
            }),
          ]}
        >
          <MoneyInput min={1} />
        </Form.Item>
        <Form.Item name="monthlyAmount" label={t('liability.monthly')} rules={[{ required: true }]}>
          <MoneyInput min={1} />
        </Form.Item>
        <Form.Item name="firstPayMonth" label={t('liability.firstPayMonth')} rules={[{ required: true }]}>
          <DatePicker picker="month" format="MM/YYYY" />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

/** Liabilities linked to their detail page; `paging` = one server page of the tenant-wide list (with the employee). */
export function LiabilitiesTable({
  rows,
  isLoading,
  error,
  paging,
  showEmployee,
}: {
  rows: LiabilityView[] | Page<LiabilityView> | undefined;
  isLoading?: boolean;
  error?: unknown;
  paging?: { page: number; size: number; onChange: (page: number, size: number) => void };
  showEmployee?: boolean;
}) {
  const { t } = useTranslation(DISCIPLINE_NS);
  return (
    <DataTable<LiabilityView>
      data={rows}
      isLoading={isLoading}
      error={error}
      paging={paging}
      locale={{ emptyText: t('liability.empty') }}
      columns={[
        {
          title: t('liability.incidentDate'),
          dataIndex: 'incidentDate',
          render: (v: string, l) => (
            <Link to="/people/liabilities/$liabilityId" params={{ liabilityId: l.id }}>
              {formatDate(v)}
            </Link>
          ),
        },
        ...(showEmployee
          ? [{ title: t('field.employee'), key: 'employee', render: (_: unknown, l: LiabilityView) => `${l.employeeNo} · ${l.employeeName}` }]
          : []),
        { title: t('field.description'), dataIndex: 'description', ellipsis: true },
        { title: t('liability.compensation'), key: 'comp', align: 'right', render: (_, l) => formatMoney(l.compensationAmount, l.currencyCode) },
        { title: t('liability.monthly'), key: 'monthly', align: 'right', render: (_, l) => formatMoney(l.monthlyAmount, l.currencyCode) },
        { title: t('liability.instalments'), dataIndex: 'instalmentCount', align: 'right' },
        { title: t('liability.firstPayMonth'), dataIndex: 'firstPayMonth', render: (v: string) => month(v) },
        { title: t('field.decisionNo'), dataIndex: 'decisionNo' },
        {
          title: t('field.status'),
          key: 'status',
          render: (_, l) => (
            <Space size={4}>
              <DisciplineStatusTag status={l.status} />
              {l.capWarning ? <span title={t('liability.capWarning')}>⚠</span> : null}
            </Space>
          ),
        },
      ]}
    />
  );
}

/** Material liabilities in the caller's scope (BR-PPL-083), filtered by status / employee, paged (P2C Dev8, gap 1). */
export function LiabilitiesPage() {
  const { t } = useTranslation(DISCIPLINE_NS);
  const navigate = useNavigate();
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<LiabilityStatus | undefined>();
  const [open, setOpen] = useState(false);
  const paging = usePaging(20);
  const q = useLiabilityList({ employmentId, status, page: paging.page, size: paging.size });
  return (
    <div>
      <PageHeader
        title={t('liability.title')}
        extra={
          <PermissionGate anyOf={P.LIABILITY_UPDATE}>
            <Button type="primary" onClick={() => setOpen(true)}>
              {t('liability.new')}
            </Button>
          </PermissionGate>
        }
      >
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
          <Select<LiabilityStatus>
            aria-label={t('field.status')}
            allowClear
            placeholder={t('allStatuses')}
            style={{ width: 200 }}
            value={status}
            onChange={(v) => {
              setStatus(v);
              paging.reset();
            }}
            options={LIABILITY_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
          />
        </Space>
      </PageHeader>
      <LiabilitiesTable rows={q.data} isLoading={q.isLoading} error={q.error} paging={paging} showEmployee />
      <LiabilityDrawer
        open={open}
        onClose={() => setOpen(false)}
        employmentId={employmentId}
        onCreated={(l) => void navigate({ to: '/people/liabilities/$liabilityId', params: { liabilityId: l.id } })}
      />
    </div>
  );
}

/** One liability: amounts, the instalment plan, the cap warning, submission to approval and cancellation. */
export function LiabilityDetailPage({ liabilityId }: { liabilityId: UUID }) {
  const { t } = useTranslation(DISCIPLINE_NS);
  const fb = useFeedback();
  const q = useLiability(liabilityId);
  const { submit, cancel } = useLiabilityActions();
  const [drawer, setDrawer] = useState<'submit' | 'cancel' | null>(null);
  const [signForm] = Form.useForm<{ signatoryName?: string; signatoryTitle?: string }>();

  const l = q.data;
  if (q.isLoading) return <Skeleton active />;
  if (q.error || !l) {
    return <Result status="404" title={t('liability.notFound')} extra={q.error ? <ProblemAlert error={q.error} /> : null} />;
  }

  const doSubmit = async () => {
    const v = await signForm.validateFields();
    try {
      await submit.mutateAsync({ id: l.id, signatoryName: v.signatoryName || null, signatoryTitle: v.signatoryTitle || null, version: l.version });
      fb.done(t('submitted'));
      setDrawer(null);
    } catch {
      /* shown in the drawer */
    }
  };
  const doCancel = async (reason: string) => {
    try {
      await cancel.mutateAsync({ id: l.id, reason, version: l.version });
      fb.done(t('liability.cancelled'));
      setDrawer(null);
    } catch {
      /* shown in the drawer */
    }
  };

  return (
    <div>
      <PageHeader
        title={
          <Space wrap>
            {t('liability.detailTitle')}
            <DisciplineStatusTag status={l.status} />
          </Space>
        }
        breadcrumb={[{ label: t('liability.title'), to: '/people/liabilities' }, { label: formatDate(l.incidentDate) }]}
        extra={
          <>
            <Link to="/people/employees/$employmentId" params={{ employmentId: l.employmentId }}>
              <Button>{t('openEmployee')}</Button>
            </Link>
            {l.disciplineCaseId ? (
              <Link to="/people/discipline/$caseId" params={{ caseId: l.disciplineCaseId }}>
                <Button>{t('liability.openCase')}</Button>
              </Link>
            ) : null}
            <PermissionGate anyOf={P.LIABILITY_UPDATE}>
              {l.status === 'DRAFT' ? (
                <Button type="primary" onClick={() => setDrawer('submit')}>
                  {t('action.submit')}
                </Button>
              ) : null}
              {l.status === 'DRAFT' || l.status === 'APPROVED' ? (
                <Button danger onClick={() => setDrawer('cancel')}>
                  {t('liability.cancel')}
                </Button>
              ) : null}
            </PermissionGate>
          </>
        }
      />
      {l.capWarning ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={t('liability.capWarning')}
          description={l.capAmount != null ? t('liability.capDetail', { pct: l.capPct ?? '', amount: formatMoney(l.capAmount, l.currencyCode) }) : undefined}
        />
      ) : null}
      <Space direction="vertical" size="large" style={{ width: '100%' }}>
        <Card size="small">
          <DescriptionList
            items={[
              { label: t('liability.incidentDate'), value: formatDate(l.incidentDate) },
              { label: t('field.description'), value: l.description, span: 2 },
              { label: t('liability.damage'), value: formatMoney(l.damageAmount, l.currencyCode) },
              { label: t('liability.compensation'), value: formatMoney(l.compensationAmount, l.currencyCode) },
              { label: t('liability.monthly'), value: formatMoney(l.monthlyAmount, l.currencyCode) },
              { label: t('liability.firstPayMonth'), value: month(l.firstPayMonth) },
              { label: t('liability.instalments'), value: l.instalmentCount },
              { label: t('liability.cap'), value: l.capPct != null ? `${l.capPct}%` : null },
              {
                label: t('field.decisionNo'),
                value: l.decisionId ? (
                  <Link to="/people/decisions/$decisionId" params={{ decisionId: l.decisionId }}>
                    {l.decisionNo ?? t('open')}
                  </Link>
                ) : (
                  l.decisionNo
                ),
              },
              { label: t('field.cancelReason'), value: l.cancelReason, hideEmpty: true },
            ]}
          />
        </Card>
        <Card size="small" title={t('liability.plan')}>
          <DataTable<Instalment>
            rowKey="seq"
            data={l.plan}
            columns={[
              { title: '#', dataIndex: 'seq', width: 60 },
              { title: t('field.payMonth'), dataIndex: 'payMonth', render: (v: string) => month(v) },
              { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (v: number) => formatMoney(v, l.currencyCode) },
            ]}
          />
        </Card>
      </Space>

      <FormDrawer
        open={drawer === 'submit'}
        onClose={() => setDrawer(null)}
        title={t('action.submit')}
        onSubmit={() => void doSubmit()}
        submitting={submit.isPending}
        error={submit.error}
      >
        <Form form={signForm} layout="vertical">
          <SignatoryFields />
        </Form>
      </FormDrawer>
      <ReasonDrawer
        open={drawer === 'cancel'}
        title={t('liability.cancel')}
        label={t('field.cancelReason')}
        hint={l.status === 'APPROVED' ? t('liability.cancelApprovedHint') : undefined}
        onClose={() => setDrawer(null)}
        onSubmit={(r) => void doCancel(r)}
        submitting={cancel.isPending}
        error={cancel.error}
      />
    </div>
  );
}
