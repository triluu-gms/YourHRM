import { useState } from 'react';
import { Alert, Button, Card, Col, Form, Row, Space, Tabs, Tag, Typography } from 'antd';
import { EditOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import {
  AsOfPicker,
  ConfirmButton,
  DataTable,
  DescriptionList,
  MoneyInput,
  PageHeader,
  ProblemAlert,
  StatusTag,
  useFeedback,
} from '@/shared/components';
import { formatDateTime, formatMoney, today } from '@/shared/format';
import { LegalEntitySelect, PayStatusTag, UsedByRuns, useName, Validity, PAY_NS } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { ComponentVersion, HistoryEntry, PayComponent, PitSplitParams } from './api';
import {
  useComponent,
  useComponentHistory,
  useDeleteVersion,
  useDependencies,
  usePitSplit,
  useRetireVersion,
  useSetComponentActive,
} from './queries';
import { ActivateModal, ComponentDrawer, SupersedeModal, VersionDrawer } from './ComponentForms';
import { FlagsSummary, TypeTag } from './components';
import { COMPONENTS_NS } from './i18n';

/** One pay component: its versions (draft → active → retired), dependencies and the PIT split preview. */
export function ComponentDetailPage({ componentId }: { componentId: UUID }) {
  const { t } = useTranslation();
  const { t: tc } = useTranslation(COMPONENTS_NS);
  const name = useName();
  const fb = useFeedback();
  const query = useComponent(componentId);
  const setActive = useSetComponentActive(componentId);
  const [editing, setEditing] = useState(false);
  const c = query.data;

  const toggle = async (active: boolean) => {
    if (!c) return;
    try {
      await setActive.mutateAsync({ active, version: c.version });
      fb.saved();
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={c ? `${c.code} – ${name(c)}` : tc('list.title')}
        breadcrumb={[{ label: tc('list.title'), to: '/payroll/components' }, { label: c?.code ?? '…' }]}
        extra={
          c ? (
            <PermissionGate anyOf={P.COMPONENT_UPDATE}>
              <Space>
                <Button icon={<EditOutlined />} onClick={() => setEditing(true)}>
                  {t('action.edit')}
                </Button>
                {c.system ? null : c.status === 'ACTIVE' ? (
                  <ConfirmButton danger title={tc('component.deactivateConfirm')} onConfirm={() => toggle(false)}>
                    {t('action.deactivate')}
                  </ConfirmButton>
                ) : (
                  <ConfirmButton title={tc('component.reactivateConfirm')} onConfirm={() => toggle(true)}>
                    {t('action.activate')}
                  </ConfirmButton>
                )}
              </Space>
            </PermissionGate>
          ) : null
        }
      />
      {query.error ? <ProblemAlert error={query.error} /> : null}
      {c ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('field.code'), value: <code>{c.code}</code> },
              { label: t('field.nameVi'), value: c.nameVi },
              { label: t('field.nameEn'), value: c.nameEn },
              { label: tc('field.type'), value: <TypeTag type={c.type} /> },
              { label: tc('field.contractAllowance'), value: c.contractAllowance ? t('common.yes') : t('common.no') },
              { label: tc('field.system'), value: c.system ? t('common.yes') : t('common.no') },
              { label: t('field.status'), value: <StatusTag status={c.status} /> },
            ]}
          />
          <Tabs
            items={[
              { key: 'versions', label: tc('version.tab'), children: <VersionsTab component={c} /> },
              { key: 'dependencies', label: tc('dependencies.tab'), children: <DependenciesTab component={c} /> },
              { key: 'pit', label: tc('pitSplit.tab'), children: <PitSplitTab component={c} /> },
            ]}
          />
          {editing ? <ComponentDrawer component={c} onClose={() => setEditing(false)} /> : null}
        </>
      ) : null}
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ versions

function VersionsTab({ component }: { component: PayComponent }) {
  const { t } = useTranslation();
  const { t: tc } = useTranslation(COMPONENTS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const canUpdate = usePermission(P.COMPONENT_UPDATE);
  const history = useComponentHistory(component.id);
  const remove = useDeleteVersion(component.id);
  const retire = useRetireVersion(component.id);
  const [editing, setEditing] = useState<ComponentVersion | 'new' | null>(null);
  const [activating, setActivating] = useState<HistoryEntry | null>(null);
  const [superseding, setSuperseding] = useState<ComponentVersion | null>(null);

  const act = async (fn: () => Promise<unknown>, done: string) => {
    try {
      await fn();
      fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  const rows = [...(history.data ?? [])].sort((a, b) => b.version.validFrom.localeCompare(a.version.validFrom));

  return (
    <div>
      <Space style={{ marginBottom: 12 }}>
        <PermissionGate anyOf={P.COMPONENT_UPDATE}>
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')} disabled={component.status !== 'ACTIVE'}>
            {tc('version.createShort')}
          </Button>
        </PermissionGate>
      </Space>
      <DataTable<HistoryEntry>
        rowKey={(r) => r.version.id}
        data={rows}
        isLoading={history.isLoading}
        error={history.error}
        locale={{ emptyText: tc('version.empty') }}
        columns={[
          { title: tp('common.validity'), key: 'validity', render: (_, r) => <Validity from={r.version.validFrom} to={r.version.validTo} /> },
          { title: tc('field.calcMethod'), key: 'calc', render: (_, r) => tc(`calcMethod.${r.version.calcMethod}`) },
          {
            title: tc('field.defaultAmount'),
            key: 'amount',
            align: 'right',
            render: (_, r) => (r.version.defaultAmount != null ? formatMoney(r.version.defaultAmount) : null),
          },
          { title: tc('version.flags'), key: 'flags', render: (_, r) => <FlagsSummary flags={r.version.flags} /> },
          { title: t('field.status'), key: 'status', render: (_, r) => <PayStatusTag status={r.version.status} /> },
          {
            title: tp('usedBy.title'),
            key: 'usedBy',
            render: (_, r) => <UsedByRuns runs={r.usedBy} />,
          },
          { title: t('field.updatedAt'), key: 'updatedAt', render: (_, r) => formatDateTime(r.updatedAt) },
          ...(canUpdate
            ? [
                {
                  title: t('field.actions'),
                  key: 'actions',
                  render: (_: unknown, r: HistoryEntry) => {
                    const v = r.version;
                    if (v.status === 'DRAFT') {
                      return (
                        <Space size={4} wrap>
                          <Button size="small" onClick={() => setEditing(v)}>
                            {t('action.edit')}
                          </Button>
                          <Button size="small" type="primary" onClick={() => setActivating(r)}>
                            {tc('version.activate')}
                          </Button>
                          <ConfirmButton
                            size="small"
                            danger
                            title={t('common.confirmDelete')}
                            onConfirm={() => act(() => remove.mutateAsync({ versionId: v.id, version: v.version }), t('common.deleted'))}
                          >
                            {t('action.delete')}
                          </ConfirmButton>
                        </Space>
                      );
                    }
                    if (v.status === 'ACTIVE') {
                      return (
                        <Space size={4} wrap>
                          <Button size="small" onClick={() => setSuperseding(v)}>
                            {tc('version.supersede')}
                          </Button>
                          {r.inUse ? null : (
                            <ConfirmButton
                              size="small"
                              danger
                              title={tc('version.retireConfirm')}
                              onConfirm={() =>
                                act(() => retire.mutateAsync({ versionId: v.id, version: v.version }), tc('version.retired'))
                              }
                            >
                              {tc('version.retire')}
                            </ConfirmButton>
                          )}
                        </Space>
                      );
                    }
                    return null;
                  },
                },
              ]
            : []),
        ]}
      />
      {editing ? (
        <VersionDrawer component={component} version={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} />
      ) : null}
      {activating ? (
        <ActivateModal
          component={component}
          version={activating.version}
          endsOther={!!activating.endsOnActivation}
          onClose={() => setActivating(null)}
        />
      ) : null}
      {superseding ? (
        <SupersedeModal
          component={component}
          version={superseding}
          onClose={() => setSuperseding(null)}
          onCreated={(draft) => {
            setSuperseding(null);
            setEditing(draft);
          }}
        />
      ) : null}
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ dependencies

function CodeList({ codes }: { codes: string[] }) {
  const { t: tc } = useTranslation(COMPONENTS_NS);
  if (codes.length === 0) return <Typography.Text type="secondary">{tc('dependencies.none')}</Typography.Text>;
  return (
    <Space size={[0, 4]} wrap>
      {codes.map((c) => (
        <Tag key={c}>
          <code>{c}</code>
        </Tag>
      ))}
    </Space>
  );
}

function DependenciesTab({ component }: { component: PayComponent }) {
  const { t: tc } = useTranslation(COMPONENTS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const [asOf, setAsOf] = useState(today());
  const deps = useDependencies(component.id, asOf);
  const d = deps.data;
  return (
    <div>
      <Space style={{ marginBottom: 12 }}>
        <AsOfPicker value={asOf} onChange={setAsOf} label={tp('common.asOf')} />
      </Space>
      {deps.error ? <ProblemAlert error={deps.error} /> : null}
      {d ? (
        <>
          {d.formula ? (
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 12 }}
              message={tc('dependencies.formula', { code: d.formula.formulaCode, no: d.formula.versionNo })}
            />
          ) : null}
          <Row gutter={16}>
            <Col xs={24} md={12}>
              <Card size="small" title={tc('dependencies.dependsOn')} style={{ marginBottom: 16 }}>
                <CodeList codes={d.dependsOn} />
                <Typography.Paragraph type="secondary" style={{ marginTop: 8, marginBottom: 4 }}>
                  {tc('dependencies.transitive')}
                </Typography.Paragraph>
                <CodeList codes={d.dependsOnTransitive} />
              </Card>
            </Col>
            <Col xs={24} md={12}>
              <Card size="small" title={tc('dependencies.usedBy')} style={{ marginBottom: 16 }}>
                <CodeList codes={d.usedBy} />
                <Typography.Paragraph type="secondary" style={{ marginTop: 8, marginBottom: 4 }}>
                  {tc('dependencies.transitive')}
                </Typography.Paragraph>
                <CodeList codes={d.usedByTransitive} />
              </Card>
            </Col>
          </Row>
        </>
      ) : null}
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ PIT split

interface SplitValues {
  amount?: number | null;
  usedInPeriod?: number | null;
  otherTaxableIncome?: number | null;
  legalEntityId?: UUID;
}

/** What part of an amount is PIT-exempt in a month (cap from the Legal Parameter Service). Nothing is stored. */
function PitSplitTab({ component }: { component: PayComponent }) {
  const { t } = useTranslation();
  const { t: tc } = useTranslation(COMPONENTS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const [form] = Form.useForm<SplitValues>();
  const [date, setDate] = useState(today());
  const [params, setParams] = useState<PitSplitParams | null>(null);
  const split = usePitSplit(component.id, params);
  const p = split.data;

  const run = (v: SplitValues) =>
    setParams({
      date,
      amount: v.amount ?? undefined,
      usedInPeriod: v.usedInPeriod ?? undefined,
      otherTaxableIncome: v.otherTaxableIncome ?? undefined,
      legalEntityId: v.legalEntityId,
    });

  return (
    <Row gutter={24}>
      <Col xs={24} md={10}>
        <Typography.Paragraph type="secondary">{tc('pitSplit.hint')}</Typography.Paragraph>
        <Form<SplitValues> form={form} layout="vertical" onFinish={run}>
          <Form.Item label={tp('common.asOf')}>
            <AsOfPicker value={date} onChange={setDate} />
          </Form.Item>
          <Form.Item name="amount" label={tc('pitSplit.amount')} rules={[{ required: true, message: tc('pitSplit.amountRequired') }]}>
            <MoneyInput style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="usedInPeriod" label={tc('pitSplit.usedInPeriod')} extra={tc('pitSplit.usedInPeriodHint')}>
            <MoneyInput style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="otherTaxableIncome" label={tc('pitSplit.otherTaxableIncome')} extra={tc('pitSplit.otherTaxableIncomeHint')}>
            <MoneyInput style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="legalEntityId" label={t('field.legalEntity')} extra={tc('pitSplit.legalEntityHint')}>
            <LegalEntitySelect />
          </Form.Item>
          <Button type="primary" htmlType="submit" loading={split.isFetching}>
            {tc('pitSplit.calculate')}
          </Button>
        </Form>
      </Col>
      <Col xs={24} md={14}>
        {split.error ? <ProblemAlert error={split.error} /> : null}
        {p && !split.error ? (
          <DescriptionList
            column={1}
            bordered
            size="small"
            items={[
              { label: tc('field.pitTreatment'), value: tc(`pitTreatment.${p.pitTreatment}`) },
              { label: tc('pitSplit.amount'), value: formatMoney(p.amount) },
              { label: tc('pitSplit.exempt'), value: <strong>{formatMoney(p.exempt)}</strong> },
              { label: tc('pitSplit.taxable'), value: <strong>{formatMoney(p.taxable)}</strong> },
              { label: tc('pitSplit.cap'), value: p.cap != null ? formatMoney(p.cap) : null, hideEmpty: true },
              { label: tc('field.pitCapPeriod'), value: p.capPeriod ? tc(`capPeriod.${p.capPeriod}`, { defaultValue: p.capPeriod }) : null, hideEmpty: true },
              { label: tc('pitSplit.capSource'), value: p.capSource ? tc(`capSource.${p.capSource}`, { defaultValue: p.capSource }) : null, hideEmpty: true },
              { label: tc('field.pitCapParamKey'), value: p.capKey ? <code>{p.capKey}</code> : null, hideEmpty: true },
              { label: tc('pitSplit.capRemainingBefore'), value: p.capRemainingBefore != null ? formatMoney(p.capRemainingBefore) : null, hideEmpty: true },
              { label: tc('pitSplit.usedInPeriodAfter'), value: p.usedInPeriodAfter != null ? formatMoney(p.usedInPeriodAfter) : null, hideEmpty: true },
              { label: tc('pitSplit.taxableLimit'), value: p.taxableLimit != null ? formatMoney(p.taxableLimit) : null, hideEmpty: true },
              { label: tc('pitSplit.legalPack'), value: p.legalPackVersion, hideEmpty: true },
              { label: tc('pitSplit.version'), value: <PayStatusTag status={p.versionStatus} /> },
            ]}
          />
        ) : null}
      </Col>
    </Row>
  );
}
