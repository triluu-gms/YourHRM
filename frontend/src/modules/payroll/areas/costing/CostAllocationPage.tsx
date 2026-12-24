import { useState } from 'react';
import { Button, Card, DatePicker, Form, Input, InputNumber, Radio, Select, Space, Table, Tabs, Tag, Typography } from 'antd';
import { DeleteOutlined, ImportOutlined, PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { http, type UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { CostCentreName, EmployeeSelect, iso, LegalEntityName, LegalEntitySelect, toExclusiveEnd, useCostCentres, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { ALLOC_BASES, type AllocRule, type AllocShare } from './api';
import { useAllocate, useAllocRules, useCreateAllocRule, useDeleteAllocRule, useDeleteHours, useProjectHours, useRunAllocation, useSaveHours } from './queries';
import { COSTING_NS } from './i18n';

/** ERP project code (PAY-P2-07): 1..50 characters, letters / digits first, then letters, digits, space . _ - / */
const PROJECT_CODE_RE = /^[\p{L}\p{N}][\p{L}\p{N} ._/-]{0,49}$/u;
/** The import type of project hours in Core's import engine (PAY-P2-07). */
const PROJECT_HOURS_IMPORT_TYPE = 'PAY_PROJECT_HOURS';

function CostCentreSelect(props: { value?: UUID; onChange?: (v: UUID | undefined) => void; 'aria-label'?: string }) {
  const q = useCostCentres();
  return (
    <Select<UUID>
      showSearch
      allowClear
      optionFilterProp="label"
      loading={q.isLoading}
      style={{ minWidth: 200 }}
      options={(q.data ?? []).map((c) => ({ value: c.id, label: c.name ? `${c.code} – ${c.name}` : c.code }))}
      {...props}
    />
  );
}

const Target = ({ costCentreId, projectCode }: { costCentreId?: UUID | null; projectCode?: string | null }) => (
  <Space size={4} wrap>
    {costCentreId ? <CostCentreName id={costCentreId} /> : null}
    {projectCode ? <Tag>{projectCode}</Tag> : null}
  </Space>
);

/** Cost allocation (BR-PAY-114): rules, project hours of a month and the allocation of an approved run. */
export function CostAllocationPage() {
  const { t } = useTranslation(COSTING_NS);
  return (
    <div>
      <PageHeader title={t('alloc.title')} subTitle={t('alloc.subTitle')} />
      <Tabs
        items={[
          { key: 'rules', label: t('alloc.rulesTab'), children: <RulesTab /> },
          { key: 'hours', label: t('alloc.hoursTab'), children: <HoursTab /> },
          { key: 'run', label: t('alloc.runTab'), children: <RunTab /> },
        ]}
      />
    </div>
  );
}

interface RuleValues {
  legalEntityId: UUID;
  scope: 'LE' | 'EMPLOYMENT';
  employmentId?: UUID;
  basis: string;
  splits?: { costCentreId?: UUID; projectCode?: string; pct?: number }[];
  validFrom: Dayjs;
  lastDay?: Dayjs | null;
  note?: string;
}

function RulesTab() {
  const { t } = useTranslation(COSTING_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const q = useAllocRules();
  const create = useCreateAllocRule();
  const remove = useDeleteAllocRule();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<RuleValues>();
  const basis = Form.useWatch('basis', form);
  const scope = Form.useWatch('scope', form);
  const le = Form.useWatch('legalEntityId', form);

  const submit = async () => {
    let v: RuleValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        legalEntityId: v.legalEntityId,
        employmentId: v.scope === 'EMPLOYMENT' ? v.employmentId : null,
        basis: v.basis,
        splits:
          v.basis === 'PERCENT'
            ? (v.splits ?? []).map((s) => ({ costCentreId: s.costCentreId ?? null, projectCode: s.projectCode?.trim() || null, pct: s.pct ?? 0 }))
            : [],
        validFrom: iso(v.validFrom) as string,
        validTo: toExclusiveEnd(v.lastDay),
        note: v.note?.trim() || null,
      });
      fb.created();
      setOpen(false);
    } catch {
      // shown in the drawer
    }
  };

  return (
    <>
      <PermissionGate anyOf={P.COSTALLOC_UPDATE}>
        <Button
          type="primary"
          icon={<PlusOutlined />}
          style={{ marginBottom: 12 }}
          onClick={() => {
            create.reset();
            form.resetFields();
            setOpen(true);
          }}
        >
          {t('alloc.createRule')}
        </Button>
      </PermissionGate>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      <Table<AllocRule>
        size="small"
        rowKey="id"
        loading={q.isLoading}
        dataSource={q.data ?? []}
        pagination={false}
        locale={{ emptyText: t('alloc.noRules') }}
        columns={[
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id: UUID) => <LegalEntityName id={id} /> },
          {
            title: t('field.scope'),
            key: 'scope',
            render: (_, r) => (r.employmentId ? t('alloc.scopeEmployment') : r.orgUnitId ? t('alloc.scopeOrgUnit') : t('alloc.scopeLe')),
          },
          { title: t('field.basis'), dataIndex: 'basis', render: (b: string) => t(`basis.${b}`) },
          {
            title: t('field.splits'),
            key: 'splits',
            render: (_, r) =>
              r.basis === 'PERCENT' ? (
                <Space direction="vertical" size={0}>
                  {r.splits.map((s, i) => (
                    <span key={i}>
                      {s.pct}% · <Target costCentreId={s.costCentreId} projectCode={s.projectCode} />
                    </span>
                  ))}
                </Space>
              ) : (
                <Typography.Text type="secondary">{t('alloc.byHours')}</Typography.Text>
              ),
          },
          { title: t('field.validity'), key: 'validity', render: (_, r) => <Validity from={r.validFrom} to={r.validTo} /> },
          {
            title: '',
            key: 'actions',
            render: (_, r) => (
              <PermissionGate anyOf={P.COSTALLOC_UPDATE}>
                <ConfirmButton
                  size="small"
                  danger
                  icon={<DeleteOutlined />}
                  title={tc('common.confirmDelete')}
                  onConfirm={async () => {
                    try {
                      await remove.mutateAsync({ id: r.id, version: r.version });
                      fb.done(tc('common.deleted'));
                    } catch (e) {
                      fb.failed(e);
                    }
                  }}
                >
                  {tc('action.delete')}
                </ConfirmButton>
              </PermissionGate>
            ),
          },
        ]}
      />
      <FormDrawer open={open} onClose={() => setOpen(false)} title={t('alloc.createRule')} onSubmit={submit} submitting={create.isPending} error={create.error} width={720}>
        <Form<RuleValues> form={form} layout="vertical" initialValues={{ scope: 'LE', basis: 'PERCENT', validFrom: dayjs().startOf('month'), splits: [{ pct: 100 }] }}>
          <Form.Item name="legalEntityId" label={t('field.legalEntity')} rules={[{ required: true }]}>
            <LegalEntitySelect />
          </Form.Item>
          <Form.Item name="scope" label={t('field.scope')}>
            <Radio.Group>
              <Radio value="LE">{t('alloc.scopeLe')}</Radio>
              <Radio value="EMPLOYMENT">{t('alloc.scopeEmployment')}</Radio>
            </Radio.Group>
          </Form.Item>
          {scope === 'EMPLOYMENT' ? (
            <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true }]}>
              <EmployeeSelect legalEntityId={le} />
            </Form.Item>
          ) : null}
          <Form.Item name="basis" label={t('field.basis')} extra={basis === 'PROJECT_TIME' ? t('alloc.projectTimeHint') : t('alloc.percentHint')}>
            <Radio.Group>
              {ALLOC_BASES.map((b) => (
                <Radio key={b} value={b}>
                  {t(`basis.${b}`)}
                </Radio>
              ))}
            </Radio.Group>
          </Form.Item>
          {basis === 'PERCENT' ? (
            <Form.List name="splits">
              {(fields, { add, remove: rm }) => (
                <>
                  {fields.map((f) => (
                    <Space key={f.key} align="baseline" wrap>
                      <Form.Item name={[f.name, 'costCentreId']} label={t('field.costCentre')}>
                        <CostCentreSelect />
                      </Form.Item>
                      <Form.Item name={[f.name, 'projectCode']} label={t('field.project')} rules={[{ pattern: PROJECT_CODE_RE, message: t('alloc.projectInvalid') }]}>
                        <Input style={{ width: 200 }} placeholder="uuid" />
                      </Form.Item>
                      <Form.Item name={[f.name, 'pct']} label="%" rules={[{ required: true }]}>
                        <InputNumber min={0.0001} max={100} step={1} />
                      </Form.Item>
                      <Button type="text" icon={<DeleteOutlined />} aria-label={tc('action.delete')} onClick={() => rm(f.name)} />
                    </Space>
                  ))}
                  <Button icon={<PlusOutlined />} onClick={() => add({ pct: 0 })}>
                    {t('alloc.addSplit')}
                  </Button>
                </>
              )}
            </Form.List>
          ) : null}
          <Space wrap style={{ marginTop: 16 }}>
            <Form.Item name="validFrom" label={tc('field.validFrom')} rules={[{ required: true }]}>
              <DatePicker />
            </Form.Item>
            <Form.Item name="lastDay" label={t('field.lastDay')}>
              <DatePicker />
            </Form.Item>
          </Space>
          <Form.Item name="note" label={t('field.note')}>
            <Input.TextArea rows={2} maxLength={500} />
          </Form.Item>
        </Form>
      </FormDrawer>
    </>
  );
}

function HoursTab() {
  const { t } = useTranslation(COSTING_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const [month, setMonth] = useState<Dayjs>(dayjs().startOf('month'));
  const m = month.format('YYYY-MM-01');
  const q = useProjectHours(m);
  const save = useSaveHours();
  const remove = useDeleteHours();
  const [form] = Form.useForm<{ employmentId: UUID; costCentreId?: UUID; projectCode?: string; hours: number }>();

  const add = async () => {
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({ month: m, rows: [{ employmentId: v.employmentId, costCentreId: v.costCentreId ?? null, projectCode: v.projectCode?.trim() || null, hours: v.hours }] });
      fb.saved();
      form.resetFields();
    } catch {
      // shown below
    }
  };

  return (
    <>
      <Typography.Paragraph type="secondary">{t('alloc.hoursHint')}</Typography.Paragraph>
      <Space style={{ marginBottom: 12 }}>
        <span>{t('field.month')}</span>
        <DatePicker picker="month" value={month} allowClear={false} onChange={(d) => d && setMonth(d.startOf('month'))} aria-label={t('field.month')} />
        <PermissionGate anyOf={P.COSTALLOC_UPDATE}>
          <Link to="/core/imports">
            <Button icon={<ImportOutlined />} title={t('alloc.importHint', { type: PROJECT_HOURS_IMPORT_TYPE })}>
              {t('alloc.import')}
            </Button>
          </Link>
        </PermissionGate>
      </Space>
      <PermissionGate anyOf={P.COSTALLOC_UPDATE}>
        <Card size="small" style={{ marginBottom: 12 }}>
          <Form form={form} layout="inline">
            <Form.Item name="employmentId" rules={[{ required: true }]} label={t('field.employee')}>
              <EmployeeSelect style={{ width: 240 }} />
            </Form.Item>
            <Form.Item name="costCentreId" label={t('field.costCentre')}>
              <CostCentreSelect />
            </Form.Item>
            <Form.Item name="projectCode" label={t('field.project')} rules={[{ pattern: PROJECT_CODE_RE, message: t('alloc.projectInvalid') }]}>
              <Input style={{ width: 200 }} maxLength={50} placeholder={t('alloc.projectPlaceholder')} />
            </Form.Item>
            <Form.Item name="hours" label={t('field.hours')} rules={[{ required: true }]}>
              <InputNumber min={0.01} max={744} />
            </Form.Item>
            <Button type="primary" onClick={add} loading={save.isPending}>
              {tc('action.save')}
            </Button>
          </Form>
          {save.error ? <ProblemAlert error={save.error} style={{ marginTop: 8 }} /> : null}
        </Card>
      </PermissionGate>
      <Table
        size="small"
        rowKey="id"
        loading={q.isLoading}
        dataSource={q.data ?? []}
        pagination={false}
        columns={[
          { title: t('field.employee'), dataIndex: 'employmentId', render: (id: UUID) => <code>{id.slice(0, 8)}…</code> },
          { title: t('field.target'), key: 'target', render: (_, r) => <Target costCentreId={r.costCentreId} projectCode={r.projectCode} /> },
          { title: t('field.hours'), dataIndex: 'hours', align: 'right' },
          { title: t('field.source'), dataIndex: 'source' },
          {
            title: '',
            key: 'del',
            render: (_, r) => (
              <PermissionGate anyOf={P.COSTALLOC_UPDATE}>
                <Button size="small" type="text" danger icon={<DeleteOutlined />} aria-label={tc('action.delete')} onClick={() => remove.mutate(r.id)} />
              </PermissionGate>
            ),
          },
        ]}
      />
    </>
  );
}

function RunTab() {
  const { t } = useTranslation(COSTING_NS);
  const fb = useFeedback();
  const runs = useQuery({
    queryKey: ['pay', 'costing', 'runs'] as const,
    queryFn: () => http.get<{ id: UUID; runNo: string; status: string }[]>('/payroll/runs', { params: {} }),
  });
  const [runId, setRunId] = useState<UUID | undefined>();
  const q = useRunAllocation(runId);
  const allocate = useAllocate();
  const approved = (runs.data ?? []).filter((r) => ['APPROVED', 'PAID', 'CLOSED'].includes(r.status));
  return (
    <>
      <Space style={{ marginBottom: 12 }} wrap>
        <span>{t('field.run')}</span>
        <Select<UUID>
          aria-label={t('field.run')}
          style={{ width: 280 }}
          showSearch
          optionFilterProp="label"
          loading={runs.isLoading}
          value={runId}
          onChange={setRunId}
          options={approved.map((r) => ({ value: r.id, label: `${r.runNo} (${r.status})` }))}
        />
        <PermissionGate anyOf={P.COSTALLOC_UPDATE}>
          <Button
            type="primary"
            disabled={!runId}
            loading={allocate.isPending}
            onClick={async () => {
              try {
                await allocate.mutateAsync(runId as UUID);
                fb.done(t('alloc.allocated'));
              } catch (e) {
                fb.failed(e);
              }
            }}
          >
            {t('alloc.allocate')}
          </Button>
        </PermissionGate>
      </Space>
      <Typography.Paragraph type="secondary">{t('alloc.runHint')}</Typography.Paragraph>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {q.data ? (
        <>
          <Space style={{ marginBottom: 8 }}>
            <span>
              {t('alloc.totalCost')}: <strong>{formatMoney(q.data.totalCost)}</strong>
            </span>
            <span>
              {t('alloc.allocatedTotal')}: <strong data-testid="allocated-total">{formatMoney(q.data.allocated)}</strong>
            </span>
          </Space>
          <Table
            size="small"
            rowKey="employmentId"
            dataSource={q.data.items}
            pagination={false}
            columns={[
              { title: t('field.employee'), dataIndex: 'employmentId', render: (id: UUID) => <code>{id.slice(0, 8)}…</code> },
              { title: t('alloc.cost'), dataIndex: 'cost', align: 'right', render: (v: number) => formatMoney(v) },
              {
                title: t('alloc.shares'),
                dataIndex: 'shares',
                render: (shares: AllocShare[], r) =>
                  shares.length === 0 ? (
                    <Tag color="orange">{t('alloc.notAllocated')}</Tag>
                  ) : (
                    <Space direction="vertical" size={0}>
                      {shares.map((s, i) => (
                        <span key={i}>
                          {t(`basis.${s.basis}`)} {s.pct}% = {formatMoney(s.amount)} · <Target costCentreId={s.costCentreId} projectCode={s.projectCode} />
                        </span>
                      ))}
                      {r.note ? <Typography.Text type="warning">{t(`note.${r.note}`, { defaultValue: r.note })}</Typography.Text> : null}
                    </Space>
                  ),
              },
            ]}
          />
        </>
      ) : null}
    </>
  );
}
