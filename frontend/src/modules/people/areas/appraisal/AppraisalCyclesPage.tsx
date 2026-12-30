import { useEffect, useState } from 'react';
import { Button, DatePicker, Dropdown, Form, Input, Select, Space, Tag } from 'antd';
import type { Dayjs } from 'dayjs';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { usePermission } from '@/shared/auth';
import { DATE_FORMAT, formatDate } from '@/shared/format';
import { applyFieldErrors, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { CYCLE_TYPES, nextPhases, type CycleView } from './api';
import { useAdvanceCycle, useCreateCycle, useCycles, useLaunchCycle, useTemplates } from './queries';
import { APPRAISAL_NS } from './i18n';

/** Appraisal cycles (BR-PPL-090): create, launch over the population, move through the phases. */
export function AppraisalCyclesPage() {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const canUpdate = usePermission(P.APPRAISAL_UPDATE);
  const query = useCycles();
  const launch = useLaunchCycle();
  const advance = useAdvanceCycle();
  const [creating, setCreating] = useState(false);

  const doLaunch = async (c: CycleView) => {
    try {
      const r = await launch.mutateAsync({ id: c.id, version: c.version });
      fb.done(ta('cycles.launched', { count: r.created }));
    } catch (e) {
      fb.failed(e);
    }
  };

  const doAdvance = async (c: CycleView, phase: CycleView['phase']) => {
    try {
      await advance.mutateAsync({ id: c.id, phase, version: c.version });
      fb.done(ta('cycles.advanced'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={ta('cycles.title')}
        subTitle={ta('cycles.intro')}
        extra={
          canUpdate ? (
            <Button type="primary" onClick={() => setCreating(true)}>
              {ta('cycles.new')}
            </Button>
          ) : null
        }
      />
      <DataTable<CycleView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: ta('cycles.empty') }}
        columns={[
          {
            title: ta('cycles.code'),
            dataIndex: 'code',
            render: (v: string, c) => (
              <Link to="/people/appraisal-cycles/$cycleId" params={{ cycleId: c.id }}>
                {v}
              </Link>
            ),
          },
          { title: ta('cycles.name'), dataIndex: 'name' },
          { title: ta('cycles.type'), dataIndex: 'cycleType', render: (v: string) => ta(`types.${v}`, { defaultValue: v }) },
          {
            title: ta('cycles.period'),
            key: 'period',
            render: (_, c) => `${formatDate(c.periodStart)} – ${formatDate(c.periodEnd)}`,
          },
          {
            title: ta('cycles.phase'),
            dataIndex: 'phase',
            render: (v: string) => <Tag color={v === 'CLOSED' ? 'green' : v === 'CANCELLED' ? 'default' : 'blue'}>{ta(`phases.${v}`)}</Tag>,
          },
          { title: ta('cycles.count'), dataIndex: 'appraisalCount', align: 'right' },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, c) =>
              canUpdate ? (
                <Space size={0}>
                  {c.phase === 'PLANNING' && (
                    <ConfirmButton type="link" size="small" title={ta('cycles.launchConfirm')} onConfirm={() => doLaunch(c)}>
                      {ta('cycles.launch')}
                    </ConfirmButton>
                  )}
                  {nextPhases(c.phase).length > 0 && (
                    <Dropdown
                      menu={{
                        items: nextPhases(c.phase).map((p) => ({ key: p, label: ta(`phases.${p}`) })),
                        onClick: ({ key }) => void doAdvance(c, key as CycleView['phase']),
                      }}
                    >
                      <Button type="link" size="small">
                        {ta('cycles.advance')}
                      </Button>
                    </Dropdown>
                  )}
                </Space>
              ) : null,
          },
        ]}
      />
      <CreateCycleDrawer open={creating} onClose={() => setCreating(false)} />
    </div>
  );
}

interface CycleForm {
  code: string;
  name: string;
  cycleType: string;
  templateId: string;
  period: [Dayjs, Dayjs];
  goalSettingDue?: Dayjs | null;
  selfReviewDue?: Dayjs | null;
  managerReviewDue?: Dayjs | null;
}

function CreateCycleDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<CycleForm>();
  const create = useCreateCycle();
  const templates = useTemplates();

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    create.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: CycleForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        code: v.code.trim(),
        name: v.name.trim(),
        cycleType: v.cycleType,
        templateId: v.templateId,
        periodStart: toIsoDate(v.period[0]) as string,
        periodEnd: toIsoDate(v.period[1]) as string,
        goalSettingDue: toIsoDate(v.goalSettingDue),
        selfReviewDue: toIsoDate(v.selfReviewDue),
        managerReviewDue: toIsoDate(v.managerReviewDue),
      });
      fb.done(ta('cycles.created'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const required = [{ required: true, message: ta('cycles.required') }];
  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={ta('cycles.new')}
      onSubmit={() => void submit()}
      submitting={create.isPending}
      error={create.error}
    >
      <Form form={form} layout="vertical" initialValues={{ cycleType: 'ANNUAL' }}>
        <Form.Item name="code" label={ta('cycles.code')} rules={[...required, { max: 50 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="name" label={ta('cycles.name')} rules={[...required, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="cycleType" label={ta('cycles.type')} rules={required}>
          <Select options={CYCLE_TYPES.map((c) => ({ value: c, label: ta(`types.${c}`) }))} />
        </Form.Item>
        <Form.Item name="templateId" label={ta('cycles.template')} rules={required}>
          <Select
            loading={templates.isLoading}
            options={(templates.data ?? []).filter((x) => x.active).map((x) => ({ value: x.id, label: `${x.code} – ${x.name}` }))}
          />
        </Form.Item>
        <Form.Item name="period" label={ta('cycles.period')} rules={required}>
          <DatePicker.RangePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="goalSettingDue" label={ta('cycles.goalSettingDue')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="selfReviewDue" label={ta('cycles.selfReviewDue')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="managerReviewDue" label={ta('cycles.managerReviewDue')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
