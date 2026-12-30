import { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Descriptions,
  Empty,
  Form,
  Input,
  List,
  Modal,
  Select,
  Space,
  Switch,
  Table,
  Tag,
  Typography,
} from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, localizedName, today } from '@/shared/format';
import { CorePermissions as P } from '../../../permissions';
import { useCostCentreLookup, useOrgTree, useOrgUnitTypes } from '../queries';
import { orgUnitLabel } from '../orgTree';
import { OrgUnitTreeSelect, PositionSelect } from '../../positions/widgets';
import {
  CHANGE_TYPES,
  type ChangeRequest,
  type ChangeType,
  type Impact,
  type MappingCandidates,
  type MappingRequest,
  type ReorgChange,
  type ReorgPackage,
} from './api';
import {
  useActivateReorg,
  useAddReorgChange,
  useAutoMap,
  useCancelReorg,
  useImpact,
  useMappingCandidates,
  useReorgPackage,
  useRemoveReorgChange,
  useSaveMappings,
  useSubmitReorg,
} from './queries';
import { ReorgStatusTag } from './widgets';
import { REORG_NS } from './i18n';

const CANCELLABLE = ['DRAFT', 'PENDING_APPROVAL', 'SCHEDULED'];

/**
 * One restructuring package (BR-CORE-013..015): its changes, the position / employee mapping of closing units, the
 * impact dry run, and the lifecycle actions (submit with a retro reason, cancel, activate now).
 */
export function ReorgPackageDetailPage({ packageId }: { packageId: UUID }) {
  const { t } = useTranslation(REORG_NS);
  const query = useReorgPackage(packageId);
  const canManage = usePermission(P.REORG_MANAGE);
  const pkg = query.data;
  if (query.error) return <ProblemAlert error={query.error} />;
  if (!pkg) return <Card loading />;
  const draft = pkg.status === 'DRAFT';
  const editable = draft && canManage;

  return (
    <div>
      <PageHeader
        title={`${pkg.code} – ${pkg.name}`}
        breadcrumb={[{ label: t('detail.back'), to: '/core/reorg-packages' }]}
        extra={canManage ? <PackageActions pkg={pkg} /> : null}
      />
      <Descriptions size="small" column={{ xs: 1, md: 3 }} style={{ marginBottom: 16 }}>
        <Descriptions.Item label={t('field.status')}>
          <ReorgStatusTag status={pkg.status} />
        </Descriptions.Item>
        <Descriptions.Item label={t('field.effectiveDate')}>
          <Space>
            {formatDate(pkg.effectiveDate)}
            {pkg.retro || pkg.effectiveDate < today() ? <Tag color="orange">{t('field.retro')}</Tag> : null}
          </Space>
        </Descriptions.Item>
        <Descriptions.Item label={t('field.legalEntity')}>{pkg.legalEntityCode ?? '—'}</Descriptions.Item>
        {pkg.description ? (
          <Descriptions.Item label={t('field.description')} span={3}>
            {pkg.description}
          </Descriptions.Item>
        ) : null}
        {pkg.retroReason ? (
          <Descriptions.Item label={t('field.retroReason')} span={3}>
            {pkg.retroReason}
          </Descriptions.Item>
        ) : null}
        {pkg.cancelReason ? (
          <Descriptions.Item label={t('field.cancelReason')} span={3}>
            {pkg.cancelReason}
          </Descriptions.Item>
        ) : null}
      </Descriptions>
      {pkg.movedCount != null ? (
        <Alert
          style={{ marginBottom: 12 }}
          type={pkg.failedCount ? 'warning' : 'success'}
          message={t('detail.progress', { moved: pkg.movedCount, failed: pkg.failedCount ?? 0 })}
        />
      ) : null}
      {pkg.errorMessage ? (
        <Alert style={{ marginBottom: 12 }} type="error" message={t('detail.error', { message: pkg.errorMessage })} />
      ) : null}
      {pkg.payrollLockedThrough ? (
        <Alert
          style={{ marginBottom: 12 }}
          type="warning"
          message={t('detail.payrollLocked', { date: formatDate(pkg.payrollLockedThrough) })}
        />
      ) : null}

      <ChangesCard pkg={pkg} editable={editable} />
      <MappingsCard pkg={pkg} editable={editable} />
      {draft ? <ImpactCard pkg={pkg} /> : null}
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ actions

function PackageActions({ pkg }: { pkg: ReorgPackage }) {
  const { t } = useTranslation(REORG_NS);
  const fb = useFeedback();
  const submit = useSubmitReorg(pkg.id);
  const cancel = useCancelReorg(pkg.id);
  const activate = useActivateReorg(pkg.id);
  const [dialog, setDialog] = useState<'submit' | 'cancel' | null>(null);
  const [text, setText] = useState('');
  const retro = pkg.effectiveDate < today();

  const doSubmit = async () => {
    if (retro && !text.trim()) return;
    try {
      const result = await submit.mutateAsync({ retroReason: retro ? text.trim() : null, version: pkg.version });
      // CORE-P2-01/02: a Tenant Owner's package is self-approved in the workflow engine and comes back decided
      fb.done(t(result.status === 'PENDING_APPROVAL' ? 'detail.submitted' : 'detail.selfApproved'));
      setDialog(null);
    } catch {
      // shown in the dialog
    }
  };
  const doCancel = async () => {
    if (!text.trim()) return;
    try {
      await cancel.mutateAsync({ reason: text.trim(), version: pkg.version });
      fb.done(t('detail.cancelled'));
      setDialog(null);
    } catch {
      // shown in the dialog
    }
  };
  const open = (d: 'submit' | 'cancel') => {
    setText('');
    submit.reset();
    cancel.reset();
    if (d === 'submit' && !retro) {
      void doSubmit();
      return;
    }
    setDialog(d);
  };

  return (
    <Space wrap>
      {pkg.status === 'DRAFT' ? (
        <Button type="primary" loading={submit.isPending} onClick={() => open('submit')}>
          {t('detail.submit')}
        </Button>
      ) : null}
      {pkg.status === 'SCHEDULED' && pkg.effectiveDate <= today() ? (
        <Button
          loading={activate.isPending}
          onClick={() =>
            activate.mutate(undefined, { onSuccess: () => fb.done(t('detail.activated')), onError: fb.failed })
          }
        >
          {t('detail.activate')}
        </Button>
      ) : null}
      {CANCELLABLE.includes(pkg.status) ? (
        <Button danger onClick={() => open('cancel')}>
          {t('detail.cancel')}
        </Button>
      ) : null}
      {submit.error && !dialog ? <ProblemAlert error={submit.error} /> : null}
      <Modal
        open={dialog !== null}
        title={dialog === 'submit' ? t('detail.submitRetroTitle') : t('detail.cancel')}
        onCancel={() => setDialog(null)}
        onOk={() => void (dialog === 'submit' ? doSubmit() : doCancel())}
        okButtonProps={{ disabled: !text.trim(), loading: submit.isPending || cancel.isPending }}
        destroyOnHidden
      >
        {dialog === 'submit' ? <Typography.Paragraph>{t('detail.submitRetroHint')}</Typography.Paragraph> : null}
        <Form layout="vertical">
          <Form.Item
            label={dialog === 'submit' ? t('field.retroReason') : t('field.cancelReason')}
            required
            htmlFor="reorg-reason"
          >
            <Input.TextArea id="reorg-reason" rows={3} maxLength={2000} value={text} onChange={(e) => setText(e.target.value)} />
          </Form.Item>
        </Form>
        {dialog === 'submit' && submit.error ? <ProblemAlert error={submit.error} /> : null}
        {dialog === 'cancel' && cancel.error ? <ProblemAlert error={cancel.error} /> : null}
      </Modal>
    </Space>
  );
}

// ------------------------------------------------------------------------------------------------ changes

function describeAttributes(c: ReorgChange): string {
  const a = c.attributes ?? {};
  return ['code', 'nameVi', 'nameEn']
    .map((k) => a[k])
    .filter((v) => typeof v === 'string' && v)
    .join(' · ');
}

function ChangesCard({ pkg, editable }: { pkg: ReorgPackage; editable: boolean }) {
  const { t } = useTranslation(REORG_NS);
  const { t: tc } = useTranslation();
  const [adding, setAdding] = useState(false);
  const remove = useRemoveReorgChange(pkg.id);
  const fb = useFeedback();
  const unit = (code?: string | null, name?: string | null) => (code ? `${code}${name ? ` – ${name}` : ''}` : '—');
  return (
    <Card
      title={t('detail.changes')}
      style={{ marginBottom: 16 }}
      extra={
        editable ? (
          <Button icon={<PlusOutlined />} onClick={() => setAdding(true)}>
            {t('detail.addChange')}
          </Button>
        ) : null
      }
    >
      <Table<ReorgChange>
        size="small"
        rowKey="id"
        pagination={false}
        dataSource={pkg.changes ?? []}
        locale={{ emptyText: t('detail.noChanges') }}
        columns={[
          { title: '#', dataIndex: 'seqNo', width: 48 },
          {
            title: t('field.changeType'),
            dataIndex: 'changeType',
            render: (v: string) => t(`changeType.${v}`, { defaultValue: v }),
          },
          { title: t('field.orgUnit'), key: 'unit', render: (_: unknown, c) => unit(c.orgUnitCode, c.orgUnitName) },
          { title: t('field.target'), key: 'target', render: (_: unknown, c) => unit(c.targetCode, c.targetName) },
          {
            title: t('field.newParent'),
            key: 'parent',
            render: (_: unknown, c) => unit(c.newParentCode, c.newParentName),
          },
          { title: tc('field.description'), key: 'attrs', render: (_: unknown, c) => describeAttributes(c) },
          {
            title: t('field.status'),
            key: 'status',
            render: (_: unknown, c) =>
              c.errorMessage ? <Typography.Text type="danger">{c.errorMessage}</Typography.Text> : c.status,
          },
          ...(editable
            ? [
                {
                  title: tc('field.actions'),
                  key: 'actions',
                  render: (_: unknown, c: ReorgChange) => (
                    <Button
                      size="small"
                      danger
                      icon={<DeleteOutlined />}
                      aria-label={t('detail.removeChange', { seq: c.seqNo })}
                      loading={remove.isPending && remove.variables === c.id}
                      onClick={() => remove.mutate(c.id, { onError: fb.failed })}
                    />
                  ),
                },
              ]
            : []),
        ]}
      />
      {adding ? <AddChangeDrawer pkg={pkg} onClose={() => setAdding(false)} /> : null}
    </Card>
  );
}

interface ChangeValues {
  changeType: ChangeType;
  orgUnitId?: UUID;
  targetOrgUnitId?: UUID;
  newParentId?: UUID;
  code?: string;
  nameVi?: string;
  nameEn?: string;
  typeId?: UUID;
  managerPositionId?: UUID;
  costCentreId?: UUID;
  closeSource?: boolean;
}

const NEEDS_UNIT: ChangeType[] = CHANGE_TYPES.filter((c) => c !== 'CREATE');
const NEEDS_TARGET: ChangeType[] = ['MERGE', 'SPLIT'];
const NEEDS_PARENT: ChangeType[] = ['CREATE', 'MOVE'];
const HAS_NAMES: ChangeType[] = ['CREATE', 'RENAME', 'CHANGE_ATTRIBUTES'];

function AddChangeDrawer({ pkg, onClose }: { pkg: ReorgPackage; onClose: () => void }) {
  const { t } = useTranslation(REORG_NS);
  const { i18n } = useTranslation();
  const fb = useFeedback();
  const [form] = Form.useForm<ChangeValues>();
  const type = Form.useWatch('changeType', form) as ChangeType | undefined;
  const add = useAddReorgChange(pkg.id);
  const types = useOrgUnitTypes();
  const costCentres = useCostCentreLookup(
    type === 'CHANGE_COST_CENTRE' ? (pkg.legalEntityId ?? undefined) : undefined,
    pkg.effectiveDate,
  );
  // the units as they are on the effective date
  const asOf = pkg.effectiveDate;
  const inEntity = useMemo(
    () => (pkg.legalEntityId ? (u: { legalEntityId: UUID }) => u.legalEntityId === pkg.legalEntityId : undefined),
    [pkg.legalEntityId],
  );

  const submit = async () => {
    let v: ChangeValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const attributes: Record<string, unknown> = {};
    const put = (k: string, val: unknown) => {
      if (val !== undefined && val !== null && val !== '') attributes[k] = typeof val === 'string' ? val.trim() : val;
    };
    put('code', v.code);
    put('nameVi', v.nameVi);
    put('nameEn', v.nameEn);
    put('typeId', v.typeId);
    put('managerPositionId', v.managerPositionId);
    put('costCentreId', v.costCentreId);
    if (v.changeType === 'SPLIT') attributes.closeSource = v.closeSource !== false;
    const body: ChangeRequest = {
      changeType: v.changeType,
      orgUnitId: NEEDS_UNIT.includes(v.changeType) ? v.orgUnitId : null,
      targetOrgUnitId: NEEDS_TARGET.includes(v.changeType) ? v.targetOrgUnitId : null,
      newParentId: NEEDS_PARENT.includes(v.changeType) ? v.newParentId : null,
      attributes,
    };
    try {
      await add.mutateAsync(body);
      fb.saved();
      onClose();
    } catch {
      // shown by the drawer's problem alert
    }
  };

  const required = [{ required: true, message: t('validation.required') }];
  return (
    <FormDrawer
      open
      onClose={onClose}
      title={t('detail.addChange')}
      onSubmit={() => void submit()}
      submitting={add.isPending}
      error={add.error}
      width={560}
    >
      <Form<ChangeValues> form={form} layout="vertical" initialValues={{ changeType: 'MERGE', closeSource: true }}>
        <Form.Item name="changeType" label={t('field.changeType')} rules={required}>
          <Select options={CHANGE_TYPES.map((c) => ({ value: c, label: t(`changeType.${c}`) }))} />
        </Form.Item>
        {type && NEEDS_UNIT.includes(type) ? (
          <Form.Item name="orgUnitId" label={t('field.orgUnit')} rules={required}>
            <OrgUnitTreeSelect asOf={asOf} filter={inEntity} />
          </Form.Item>
        ) : null}
        {type && NEEDS_TARGET.includes(type) ? (
          <Form.Item name="targetOrgUnitId" label={t('field.target')} rules={required}>
            <OrgUnitTreeSelect asOf={asOf} filter={inEntity} />
          </Form.Item>
        ) : null}
        {type && NEEDS_PARENT.includes(type) ? (
          <Form.Item name="newParentId" label={t('field.newParent')} rules={type === 'MOVE' ? required : undefined}>
            <OrgUnitTreeSelect allowClear asOf={asOf} filter={inEntity} />
          </Form.Item>
        ) : null}
        {type === 'CREATE' ? (
          <>
            <Form.Item name="code" label={t('field.newCode')} rules={required}>
              <Input maxLength={32} />
            </Form.Item>
            <Form.Item name="typeId" label={t('field.type')} rules={required}>
              <Select
                loading={types.isLoading}
                options={(types.data ?? []).map((ty) => ({ value: ty.id, label: localizedName(ty, i18n.language) }))}
              />
            </Form.Item>
          </>
        ) : null}
        {type && HAS_NAMES.includes(type) ? (
          <>
            <Form.Item name="nameVi" label={t('field.nameVi')} rules={type === 'CHANGE_ATTRIBUTES' ? undefined : required}>
              <Input maxLength={200} />
            </Form.Item>
            <Form.Item name="nameEn" label={t('field.nameEn')}>
              <Input maxLength={200} />
            </Form.Item>
          </>
        ) : null}
        {type === 'CHANGE_MANAGER' ? (
          <Form.Item name="managerPositionId" label={t('field.managerPosition')} rules={required}>
            <PositionSelect asOf={asOf} legalEntityId={pkg.legalEntityId ?? undefined} />
          </Form.Item>
        ) : null}
        {type === 'CHANGE_COST_CENTRE' ? (
          <Form.Item name="costCentreId" label={t('field.costCentre')} rules={required}>
            <Select
              loading={costCentres.isLoading}
              options={(costCentres.data ?? []).map((c) => ({ value: c.id, label: `${c.code} – ${c.name}` }))}
            />
          </Form.Item>
        ) : null}
        {type === 'SPLIT' ? (
          <Form.Item name="closeSource" label={t('field.closeSource')} valuePropName="checked">
            <Switch />
          </Form.Item>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ mappings

type Targets = Record<string, { to?: UUID; toPosition?: UUID }>;

function initialTargets(candidates: MappingCandidates[]): Targets {
  const out: Targets = {};
  for (const c of candidates) {
    for (const p of c.positions) out[`P:${p.positionId}`] = { to: p.mappedTo ?? c.proposedTarget ?? undefined };
    for (const e of c.employees) {
      out[`E:${e.employmentId}`] = {
        to: e.mappedTo ?? c.proposedTarget ?? undefined,
        toPosition: e.mappedToPosition ?? undefined,
      };
    }
  }
  return out;
}

function MappingsCard({ pkg, editable }: { pkg: ReorgPackage; editable: boolean }) {
  const { t } = useTranslation(REORG_NS);
  const { i18n } = useTranslation();
  const fb = useFeedback();
  const hasClosing = (pkg.changes ?? []).some((c) => ['MERGE', 'SPLIT', 'DISSOLVE'].includes(String(c.changeType)));
  const candidates = useMappingCandidates(pkg.id, hasClosing && pkg.status === 'DRAFT');
  const tree = useOrgTree({ asOf: pkg.effectiveDate });
  const autoMap = useAutoMap(pkg.id);
  const save = useSaveMappings(pkg.id);
  // the user's edits apply on top of the stored / proposed targets of the candidates they were made on
  const [edits, setEdits] = useState<{ source?: MappingCandidates[]; values: Targets }>({ values: {} });
  const targets = useMemo(() => {
    const base = initialTargets(candidates.data ?? []);
    const own = edits.source === candidates.data ? edits.values : {};
    const merged: Targets = { ...base };
    for (const [k, v] of Object.entries(own)) merged[k] = { ...base[k], ...v };
    return merged;
  }, [candidates.data, edits]);

  const unitName = useMemo(() => {
    const m = new Map((tree.data ?? []).map((u) => [u.id, orgUnitLabel(u, i18n.language)]));
    for (const c of pkg.changes ?? []) {
      if (c.changeType === 'CREATE' && c.targetOrgUnitId) m.set(c.targetOrgUnitId, `${c.targetCode ?? ''} (${t('changeType.CREATE')})`);
    }
    return m;
  }, [tree.data, pkg.changes, i18n.language, t]);

  if (!hasClosing) return null;

  // after the draft stage the stored mapping is shown read-only
  if (pkg.status !== 'DRAFT') {
    return (
      <Card title={t('detail.mappings')} style={{ marginBottom: 16 }}>
        <Table
          size="small"
          rowKey="id"
          pagination={false}
          dataSource={pkg.mappings ?? []}
          columns={[
            { title: t('field.changeType'), dataIndex: 'mappingType' },
            {
              title: t('detail.positions') + ' / ' + t('detail.employees'),
              key: 'who',
              render: (_: unknown, m) => m.positionCode ?? `${m.employeeNo ?? ''} ${m.employeeName ?? ''}`,
            },
            { title: t('field.orgUnit'), dataIndex: 'fromOrgUnitCode' },
            { title: t('detail.toUnit'), dataIndex: 'toOrgUnitCode' },
            { title: t('field.status'), dataIndex: 'status' },
          ]}
        />
      </Card>
    );
  }

  const set = (key: string, patch: { to?: UUID; toPosition?: UUID }) =>
    setEdits((prev) => {
      const values = prev.source === candidates.data ? prev.values : {};
      return { source: candidates.data, values: { ...values, [key]: { ...values[key], ...patch } } };
    });

  const doSave = () => {
    const mappings: MappingRequest[] = [];
    for (const c of candidates.data ?? []) {
      for (const p of c.positions) {
        const to = targets[`P:${p.positionId}`]?.to;
        if (to) mappings.push({ mappingType: 'POSITION', positionId: p.positionId, fromOrgUnitId: c.orgUnitId, toOrgUnitId: to });
      }
      for (const e of c.employees) {
        const tg = targets[`E:${e.employmentId}`];
        if (tg?.to) {
          mappings.push({
            mappingType: 'EMPLOYEE',
            employmentId: e.employmentId,
            assignmentKey: e.assignmentKey,
            employeeNo: e.employeeNo,
            employeeName: e.displayName,
            fromOrgUnitId: c.orgUnitId,
            toOrgUnitId: tg.to,
            toPositionId: tg.toPosition ?? null,
          });
        }
      }
    }
    save.mutate(mappings, { onSuccess: () => fb.saved(), onError: fb.failed });
  };

  return (
    <Card
      title={t('detail.mappings')}
      style={{ marginBottom: 16 }}
      loading={candidates.isLoading}
      extra={
        editable ? (
          <Space>
            <Button loading={autoMap.isPending} onClick={() => autoMap.mutate(undefined, { onError: fb.failed })}>
              {t('detail.autoMap')}
            </Button>
            <Button type="primary" loading={save.isPending} onClick={doSave}>
              {t('detail.saveMappings')}
            </Button>
          </Space>
        ) : null
      }
    >
      {(candidates.data ?? []).length === 0 ? <Empty description={t('detail.noCandidates')} /> : null}
      {(candidates.data ?? []).map((c) => {
        const allowed = (c.allowedTargets ?? []).map((id) => ({ value: id, label: unitName.get(id) ?? id }));
        return (
          <div key={c.orgUnitId} style={{ marginBottom: 16 }}>
            <Typography.Title level={5}>
              {c.orgUnitCode} – {c.orgUnitName} ({t(`changeType.${c.changeType}`, { defaultValue: c.changeType })})
            </Typography.Title>
            <Typography.Text strong>{t('detail.positions')}</Typography.Text>
            <List
              size="small"
              dataSource={c.positions}
              renderItem={(p) => (
                <List.Item
                  actions={[
                    <Select
                      key="to"
                      allowClear
                      disabled={!editable}
                      style={{ width: 260 }}
                      aria-label={`${t('detail.toUnit')} ${p.code}`}
                      value={targets[`P:${p.positionId}`]?.to}
                      onChange={(v) => set(`P:${p.positionId}`, { to: v })}
                      options={allowed}
                    />,
                  ]}
                >
                  <Space>
                    <code>{p.code}</code>
                    {p.title}
                    <Tag>{t('detail.holders', { count: p.holderCount })}</Tag>
                    {p.closesIfUnmapped && !targets[`P:${p.positionId}`]?.to ? (
                      <Tag color="orange">{t('detail.closesIfUnmapped')}</Tag>
                    ) : null}
                  </Space>
                </List.Item>
              )}
            />
            <Typography.Text strong>{t('detail.employees')}</Typography.Text>
            <List
              size="small"
              dataSource={c.employees}
              renderItem={(e) => (
                <List.Item
                  actions={[
                    <Select
                      key="to"
                      allowClear
                      disabled={!editable}
                      style={{ width: 240 }}
                      aria-label={`${t('detail.toUnit')} ${e.employeeNo ?? ''}`}
                      value={targets[`E:${e.employmentId}`]?.to}
                      onChange={(v) => set(`E:${e.employmentId}`, { to: v })}
                      options={allowed}
                    />,
                    <PositionSelect
                      key="pos"
                      allowClear
                      asOf={pkg.effectiveDate}
                      legalEntityId={pkg.legalEntityId ?? undefined}
                      style={{ width: 220 }}
                      placeholder={t('detail.toPosition')}
                      value={targets[`E:${e.employmentId}`]?.toPosition}
                      onChange={(v) => set(`E:${e.employmentId}`, { toPosition: v })}
                    />,
                  ]}
                >
                  <Space>
                    {e.employeeNo ? <code>{e.employeeNo}</code> : null}
                    {e.displayName}
                  </Space>
                </List.Item>
              )}
            />
          </div>
        );
      })}
    </Card>
  );
}

// ------------------------------------------------------------------------------------------------ impact

function ImpactCard({ pkg }: { pkg: ReorgPackage }) {
  const { t } = useTranslation(REORG_NS);
  const impact = useImpact(pkg.id);
  const result: Impact | undefined = impact.data;
  return (
    <Card
      title={t('detail.impact')}
      extra={
        <Button loading={impact.isPending} onClick={() => impact.mutate()}>
          {t('detail.runImpact')}
        </Button>
      }
    >
      <Typography.Paragraph type="secondary">{t('detail.impactHint')}</Typography.Paragraph>
      {impact.error ? <ProblemAlert error={impact.error} /> : null}
      {result ? (
        <>
          <Alert
            type={result.valid ? 'success' : 'error'}
            message={result.valid ? t('detail.valid') : t('detail.invalid')}
            style={{ marginBottom: 12 }}
          />
          <Typography.Paragraph data-testid="impact-counts">
            {t('detail.counts', {
              units: result.affectedUnits,
              positions: result.affectedPositions,
              employees: result.affectedEmployees,
              requisitions: result.openRequisitions,
              workflows: result.openWorkflowInstances,
              grants: result.scopedRoleAssignments,
            })}
          </Typography.Paragraph>
          <List
            size="small"
            dataSource={result.issues}
            renderItem={(i) => (
              <List.Item>
                <Space>
                  <Tag color={i.severity === 'BLOCKING' ? 'red' : 'gold'}>{i.severity}</Tag>
                  {i.message}
                </Space>
              </List.Item>
            )}
          />
        </>
      ) : null}
    </Card>
  );
}
