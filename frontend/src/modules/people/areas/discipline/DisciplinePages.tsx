import { useState } from 'react';
import { Button, Checkbox, DatePicker, Form, Input, InputNumber, Select, Space, Tag } from 'antd';
import { Link } from '@tanstack/react-router';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { Dayjs } from 'dayjs';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatMoney } from '@/shared/format';
import { lookupApi, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import {
  CASE_STATUSES,
  REWARD_LEVELS,
  REWARD_TYPES,
  VIOLATION_CATEGORIES,
  disciplineApi,
  type CaseStatus,
  type CaseView,
  type RewardType,
  type RewardView,
  type ViolationCategory,
} from './api';
import { DISCIPLINE_NS } from './i18n';

const keys = { cases: ['people', 'discipline', 'cases'] as const, rewards: ['people', 'discipline', 'rewards'] as const };

/** Employee search select (employee number / name) over `/people/employees`. */
function EmploymentSearch({ value, onChange, ...rest }: { value?: UUID; onChange?: (v: UUID) => void; 'aria-label'?: string }) {
  const [q, setQ] = useState('');
  const query = useQuery({
    queryKey: ['people', 'employees', 'pick', q],
    queryFn: () => lookupApi.employees({ q: q || undefined, size: 20 }),
    staleTime: 30_000,
  });
  return (
    <Select<UUID>
      {...rest}
      showSearch
      filterOption={false}
      value={value}
      onChange={onChange}
      onSearch={setQ}
      options={(query.data?.items ?? []).map((e) => ({ value: e.employmentId, label: `${e.employeeNo} · ${e.fullName}` }))}
    />
  );
}

/** Discipline cases in scope (BR-PPL-080..084): list and opening a case; hearing and decision on the case page. */
export function DisciplineCasesPage() {
  const { t } = useTranslation(DISCIPLINE_NS);
  const qc = useQueryClient();
  const feedback = useFeedback();
  const [status, setStatus] = useState<CaseStatus | undefined>();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<{
    employmentId: UUID;
    violationDate: Dayjs;
    discoveredDate?: Dayjs;
    violationCategory: ViolationCategory;
    ruleReference?: string;
    description: string;
    evidenceNote?: string;
  }>();
  const query = useQuery({ queryKey: [...keys.cases, status], queryFn: () => disciplineApi.cases(status) });
  const create = useMutation({
    mutationFn: async () => {
      const v = await form.validateFields();
      return disciplineApi.openCase({ ...v, violationDate: toIsoDate(v.violationDate)!, discoveredDate: toIsoDate(v.discoveredDate) });
    },
    onSuccess: () => {
      feedback.created();
      setOpen(false);
      void qc.invalidateQueries({ queryKey: keys.cases });
    },
  });
  return (
    <div>
      <PageHeader
        title={t('title')}
        extra={
          <PermissionGate anyOf={P.DISCIPLINE_UPDATE}>
            <Button type="primary" onClick={() => setOpen(true)}>
              {t('action.open')}
            </Button>
          </PermissionGate>
        }
      >
        <Select<CaseStatus>
          allowClear
          aria-label={t('field.status')}
          placeholder={t('allStatuses')}
          style={{ width: 220 }}
          value={status}
          onChange={setStatus}
          options={CASE_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
        />
      </PageHeader>
      <DataTable<CaseView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('field.employee'), key: 'emp', render: (_, r) => `${r.employeeNo} · ${r.employeeName}` },
          {
            title: t('field.violationDate'),
            dataIndex: 'violationDate',
            render: (v: string, r) => (
              <Link to="/people/discipline/$caseId" params={{ caseId: r.id }}>
                {formatDate(v)}
              </Link>
            ),
          },
          { title: t('field.category'), dataIndex: 'violationCategory', render: (v: string) => t(`category.${v}`) },
          { title: t('field.limitation'), dataIndex: 'limitationDeadline', render: (v?: string | null) => formatDate(v) },
          { title: t('field.sanction'), dataIndex: 'sanctionCode', render: (v?: string | null) => (v ? t(`sanction.${v}`) : '') },
          { title: t('field.decisionNo'), dataIndex: 'decisionNo' },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <Tag>{t(`status.${v}`)}</Tag> },
          { title: t('field.expungeDate'), dataIndex: 'expungeDate', render: (v?: string | null) => formatDate(v) },
        ]}
      />
      <FormDrawer
        open={open}
        onClose={() => setOpen(false)}
        title={t('action.open')}
        onSubmit={() => create.mutate()}
        submitting={create.isPending}
        error={create.error}
      >
        <Form form={form} layout="vertical" initialValues={{ violationCategory: 'GENERAL' }}>
          <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true }]}>
            <EmploymentSearch aria-label={t('field.employee')} />
          </Form.Item>
          <Form.Item name="violationDate" label={t('field.violationDate')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="violationCategory" label={t('field.category')}>
            <Select options={VIOLATION_CATEGORIES.map((c) => ({ value: c, label: t(`category.${c}`) }))} />
          </Form.Item>
          <Form.Item name="discoveredDate" label={t('field.discoveredDate')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="ruleReference" label={t('field.rule')}>
            <Input />
          </Form.Item>
          <Form.Item name="description" label={t('field.description')} rules={[{ required: true }]}>
            <Input.TextArea rows={4} />
          </Form.Item>
          <Form.Item name="evidenceNote" label={t('field.evidence')}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </FormDrawer>
    </div>
  );
}

/** Rewards (BR-PPL-085): proposal, submission to the Core approval; amounts hidden without compensation rights. */
export function RewardsPage() {
  const { t } = useTranslation(DISCIPLINE_NS);
  const qc = useQueryClient();
  const feedback = useFeedback();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<{ employmentId: UUID; rewardType: RewardType; rewardLevel: string; title: string; amount?: number; taxable: boolean; targetPayMonth?: Dayjs }>();
  const type = Form.useWatch('rewardType', form);
  const query = useQuery({ queryKey: keys.rewards, queryFn: () => disciplineApi.rewards() });
  const refresh = () => void qc.invalidateQueries({ queryKey: keys.rewards });
  const create = useMutation({
    mutationFn: async () => {
      const v = await form.validateFields();
      return disciplineApi.createReward({
        employmentId: v.employmentId,
        rewardType: v.rewardType,
        rewardLevel: v.rewardLevel as never,
        title: v.title,
        amount: v.amount ?? null,
        taxable: v.taxable,
        targetPayMonth: v.targetPayMonth ? toIsoDate(v.targetPayMonth.startOf('month')) : null,
      });
    },
    onSuccess: () => {
      feedback.created();
      setOpen(false);
      refresh();
    },
  });
  const cancel = useMutation({
    mutationFn: (r: RewardView) => disciplineApi.cancelReward(r.id, null, r.version),
    onSuccess: () => {
      feedback.saved();
      refresh();
    },
    onError: feedback.failed,
  });
  const submit = useMutation({
    mutationFn: (r: RewardView) => disciplineApi.submitReward(r.id, r.version),
    onSuccess: () => {
      feedback.saved();
      refresh();
    },
    onError: feedback.failed,
  });
  return (
    <div>
      <PageHeader
        title={t('rewardsTitle')}
        extra={
          <PermissionGate anyOf={P.REWARD_UPDATE}>
            <Button type="primary" onClick={() => setOpen(true)}>
              {t('action.newReward')}
            </Button>
          </PermissionGate>
        }
      />
      <DataTable<RewardView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('field.employee'), key: 'emp', render: (_, r) => `${r.employeeNo} · ${r.employeeName}` },
          { title: t('field.rewardTitle'), dataIndex: 'title' },
          { title: t('field.rewardType'), dataIndex: 'rewardType', render: (v: string) => t(`rewardType.${v}`) },
          {
            title: t('field.amount'),
            key: 'amount',
            render: (_, r) => (r.amountMasked ? t('masked') : r.amount != null ? formatMoney(r.amount, r.currencyCode) : ''),
          },
          { title: t('field.payMonth'), dataIndex: 'targetPayMonth', render: (v?: string | null) => formatDate(v) },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <Tag>{t(`status.${v}`)}</Tag> },
          {
            key: 'actions',
            render: (_, r) =>
              r.status === 'DRAFT' ? (
                <PermissionGate anyOf={P.REWARD_UPDATE}>
                  <Space size="small">
                    <Button size="small" loading={submit.isPending} onClick={() => submit.mutate(r)}>
                      {t('action.submit')}
                    </Button>
                    <ConfirmButton size="small" danger title={t('action.confirmCancelReward')} loading={cancel.isPending} onConfirm={() => cancel.mutate(r)}>
                      {t('action.cancelReward')}
                    </ConfirmButton>
                  </Space>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      <FormDrawer
        open={open}
        onClose={() => setOpen(false)}
        title={t('action.newReward')}
        onSubmit={() => create.mutate()}
        submitting={create.isPending}
        error={create.error}
      >
        <Form form={form} layout="vertical" initialValues={{ rewardType: 'CASH', rewardLevel: 'COMPANY', taxable: true }}>
          <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true }]}>
            <EmploymentSearch aria-label={t('field.employee')} />
          </Form.Item>
          <Form.Item name="rewardType" label={t('field.rewardType')}>
            <Select options={REWARD_TYPES.map((c) => ({ value: c, label: t(`rewardType.${c}`) }))} />
          </Form.Item>
          <Form.Item name="rewardLevel" label={t('field.rewardLevel')}>
            <Select options={REWARD_LEVELS.map((c) => ({ value: c, label: t(`rewardLevel.${c}`) }))} />
          </Form.Item>
          <Form.Item name="title" label={t('field.rewardTitle')} rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="amount" label={t('field.amount')} rules={[{ required: type === 'CASH' }]}>
            <InputNumber min={1} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="targetPayMonth" label={t('field.payMonth')} rules={[{ required: type === 'CASH' }]}>
            <DatePicker picker="month" />
          </Form.Item>
          <Form.Item name="taxable" valuePropName="checked">
            <Checkbox>{t('field.taxable')}</Checkbox>
          </Form.Item>
        </Form>
      </FormDrawer>
    </div>
  );
}
