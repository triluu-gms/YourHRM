import { useState } from 'react';
import { Button, Card, DatePicker, Form, Input, InputNumber, Space } from 'antd';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { Dayjs } from 'dayjs';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { GradeName, GradeSelect, toIsoDate } from '../../common';
import { usePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import type { Eligibility, GradeRule } from './api';
import { useCreateRule, useDue, useGradeRules, usePropose } from './queries';
import './i18n';

/** BR-PPL-042: who is due for the next grade step, the step rules, and the proposal as a draft mass change. */
export function GradeProgressionPage() {
  const { t } = useTranslation('people-org');
  const fb = useFeedback();
  const navigate = useNavigate();
  const canManage = usePermission(P.GRADE_PROGRESSION_MANAGE);
  const [withinDays, setWithinDays] = useState(60);
  const due = useDue(withinDays);
  const rules = useGradeRules();
  const propose = usePropose();
  const [creating, setCreating] = useState(false);

  const doPropose = async () => {
    try {
      const batches = await propose.mutateAsync({ withinDays });
      fb.done(t('grade.proposed', { count: batches.length }));
      const only = batches.length === 1 ? batches[0] : undefined;
      if (only) void navigate({ to: '/people/mass-changes/$batchId', params: { batchId: only.id } });
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('grade.title')} subTitle={t('grade.intro')} />
      <Card
        title={t('grade.due')}
        style={{ marginBottom: 16 }}
        extra={
          <Space>
            <span>{t('grade.withinDays')}</span>
            <InputNumber min={0} max={366} value={withinDays} onChange={(v) => setWithinDays(v ?? 0)} />
            {canManage ? (
              <Button type="primary" loading={propose.isPending} disabled={!due.data?.length} onClick={() => void doPropose()}>
                {t('grade.propose')}
              </Button>
            ) : null}
          </Space>
        }
      >
        <DataTable<Eligibility>
          rowKey="employmentId"
          data={due.data}
          isLoading={due.isLoading}
          error={due.error}
          locale={{ emptyText: t('grade.emptyDue') }}
          columns={[
            {
              title: t('common.employee'),
              key: 'employee',
              render: (_, e) => (
                <Link to="/people/employees/$employmentId" params={{ employmentId: e.employmentId }}>
                  {e.employeeNo} – {e.fullName}
                </Link>
              ),
            },
            { title: t('common.grade'), dataIndex: 'gradeId', render: (id: UUID | null) => <GradeName id={id} /> },
            { title: t('grade.gradeStart'), dataIndex: 'gradeStart', render: (v: string | null) => formatDate(v) },
            { title: t('grade.extensionMonths'), dataIndex: 'extensionMonths', align: 'right' },
            { title: t('grade.eligibleOn'), dataIndex: 'eligibleOn', render: (v: string | null) => formatDate(v) },
            { title: t('grade.nextGrade'), dataIndex: 'nextGradeId', render: (id: UUID | null) => (id ? <GradeName id={id} /> : '—') },
          ]}
        />
      </Card>
      <Card
        title={t('grade.rules')}
        extra={
          canManage ? (
            <Button onClick={() => setCreating(true)}>{t('grade.newRule')}</Button>
          ) : null
        }
      >
        <DataTable<GradeRule>
          data={rules.data}
          isLoading={rules.isLoading}
          error={rules.error}
          columns={[
            { title: t('common.grade'), dataIndex: 'gradeId', render: (id: UUID) => <GradeName id={id} /> },
            { title: t('grade.intervalMonths'), dataIndex: 'intervalMonths', align: 'right' },
            { title: t('grade.nextGrade'), dataIndex: 'nextGradeId', render: (id: UUID | null) => (id ? <GradeName id={id} /> : '—') },
            { title: t('common.from'), dataIndex: 'validFrom', render: (v: string) => formatDate(v) },
            { title: t('common.to'), dataIndex: 'validTo', render: (v: string | null) => (v ? formatDate(v) : '—') },
            { title: t('grade.note'), dataIndex: 'note' },
          ]}
        />
      </Card>
      <RuleDrawer open={creating} onClose={() => setCreating(false)} />
    </div>
  );
}

interface RuleValues {
  gradeId: UUID;
  intervalMonths: number;
  nextGradeId?: UUID;
  validFrom: Dayjs;
  note?: string;
}

function RuleDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t } = useTranslation('people-org');
  const fb = useFeedback();
  const [form] = Form.useForm<RuleValues>();
  const create = useCreateRule();
  const submit = async () => {
    let v: RuleValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        gradeId: v.gradeId,
        intervalMonths: v.intervalMonths,
        nextGradeId: v.nextGradeId ?? null,
        validFrom: toIsoDate(v.validFrom)!,
        note: v.note?.trim() || null,
      });
      fb.done(t('grade.ruleCreated'));
      form.resetFields();
      onClose();
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <FormDrawer open={open} onClose={onClose} title={t('grade.newRule')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error} width={440}>
      <Form form={form} layout="vertical">
        <Form.Item name="gradeId" label={t('common.grade')} rules={[{ required: true }]}>
          <GradeSelect />
        </Form.Item>
        <Form.Item name="intervalMonths" label={t('grade.intervalMonths')} rules={[{ required: true }]}>
          <InputNumber min={1} max={240} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="nextGradeId" label={t('grade.nextGrade')}>
          <GradeSelect />
        </Form.Item>
        <Form.Item name="validFrom" label={t('common.from')} rules={[{ required: true }]}>
          <DatePicker style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="note" label={t('grade.note')} rules={[{ max: 1000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
