import { useId, type ReactNode } from 'react';
import { Button, Card, Col, Input, InputNumber, Row, Select, Space, Switch, Tooltip, Typography } from 'antd';
import { ArrowDownOutlined, ArrowUpOutlined, DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { localizedName } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import { permissionCatalogueOptions } from '../access/queries';
import { UserPicker } from './common';
import {
  BREACH_ACTIONS,
  CONDITION_OPS,
  STEP_TYPES,
  type ApproverResolver,
  type BreachAction,
  type ConditionOp,
  type StepBranch,
  type StepCondition,
  type StepTemplate,
  type StepType,
} from './api';
import { BUILT_IN_FIELDS, DESIGNER_RESOLVERS, RESOLVER_PARAMS, allKeys, emptyResolver, hasApprovalPermission, newStep, parseHours } from './designer';
import './i18n';

/**
 * No-code step editor of the workflow designer (BR-CORE-051/053/057): ordered steps with their type, approvers,
 * conditional skip, SLA with reminders and breach action; a PARALLEL step holds branches of plain steps.
 * Controlled: `value` in, the whole new list out.
 */
export function StepsEditor({
  value,
  onChange,
  conditionFields,
  allowsAutoApprove,
  nested = false,
  allSteps,
  defaultPermission,
}: {
  value: StepTemplate[];
  onChange: (steps: StepTemplate[]) => void;
  conditionFields: string[];
  allowsAutoApprove: boolean;
  /** CORE-P2-31: the process type's `approvalPermission`, used by steps without their own. */
  defaultPermission?: string | null;
  /** Inside a parallel branch: no PARALLEL type. */
  nested?: boolean;
  /** The whole design (for unique keys); defaults to `value`. */
  allSteps?: StepTemplate[];
}) {
  const { t } = useTranslation('core-workflow');
  const root = allSteps ?? value;
  const set = (i: number, step: StepTemplate) => onChange(value.map((s, j) => (j === i ? step : s)));
  const move = (i: number, by: number) => {
    const next = [...value];
    const [s] = next.splice(i, 1);
    next.splice(i + by, 0, s!);
    onChange(next);
  };
  const add = (type: StepType) => onChange([...value, newStep(allKeys(root), type)]);

  return (
    <Space direction="vertical" size={12} style={{ width: '100%' }}>
      {value.length === 0 ? <Typography.Text type="secondary">{t('designer.noSteps')}</Typography.Text> : null}
      {value.map((step, i) => (
        <StepCard
          key={i}
          index={i}
          count={value.length}
          step={step}
          nested={nested}
          root={root}
          conditionFields={conditionFields}
          allowsAutoApprove={allowsAutoApprove}
          defaultPermission={defaultPermission}
          onChange={(s) => set(i, s)}
          onMove={(by) => move(i, by)}
          onRemove={() => onChange(value.filter((_, j) => j !== i))}
        />
      ))}
      <Space wrap>
        <Button icon={<PlusOutlined />} onClick={() => add('SINGLE')}>
          {nested ? t('designer.addBranchStep') : t('designer.addStep')}
        </Button>
        {!nested ? (
          <Button icon={<PlusOutlined />} onClick={() => add('PARALLEL')}>
            {t('designer.addParallel')}
          </Button>
        ) : null}
      </Space>
    </Space>
  );
}

function Field({ label, children, id, help }: { label: string; children: ReactNode; id: string; help?: string }) {
  return (
    <div style={{ marginBottom: 8 }}>
      <label htmlFor={id} style={{ display: 'block', marginBottom: 4, fontWeight: 500 }}>
        {label}
      </label>
      {children}
      {help ? (
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {help}
        </Typography.Text>
      ) : null}
    </div>
  );
}

function StepCard({
  index,
  count,
  step,
  nested,
  root,
  conditionFields,
  allowsAutoApprove,
  defaultPermission,
  onChange,
  onMove,
  onRemove,
}: {
  index: number;
  count: number;
  step: StepTemplate;
  nested: boolean;
  root: StepTemplate[];
  conditionFields: string[];
  allowsAutoApprove: boolean;
  defaultPermission?: string | null;
  onChange: (s: StepTemplate) => void;
  onMove: (by: number) => void;
  onRemove: () => void;
}) {
  const { t } = useTranslation('core-workflow');
  const id = useId();
  const type = step.stepType ?? 'SINGLE';
  const patch = (p: Partial<StepTemplate>) => onChange({ ...step, ...p });
  const types = STEP_TYPES.filter((x) => !nested || x !== 'PARALLEL');

  const changeType = (next: StepType) => {
    if (next === 'PARALLEL') {
      const fresh = newStep(allKeys(root), 'PARALLEL');
      onChange({ ...fresh, stepKey: step.stepKey, nameVi: step.nameVi, nameEn: step.nameEn, branches: fresh.branches });
    } else {
      patch({
        stepType: next,
        resolver: step.resolver ?? emptyResolver(),
        branches: undefined,
        allowReturn: next === 'FYI' ? false : step.allowReturn,
        ...(next === 'FYI' ? { slaHours: null, reminderHours: null, onBreach: null } : {}),
      });
    }
  };

  const title = `${nested ? t('designer.branchStep') : t('designer.step')} ${index + 1}${step.nameVi ? ` – ${step.nameVi}` : ''}`;
  return (
    <Card
      size="small"
      type={nested ? 'inner' : undefined}
      title={<span id={`${id}-title`}>{title}</span>}
      role="group"
      aria-labelledby={`${id}-title`}
      extra={
        <Space size={4}>
          <Tooltip title={t('designer.moveUp')}>
            <Button size="small" icon={<ArrowUpOutlined />} aria-label={t('designer.moveUp')} disabled={index === 0} onClick={() => onMove(-1)} />
          </Tooltip>
          <Tooltip title={t('designer.moveDown')}>
            <Button size="small" icon={<ArrowDownOutlined />} aria-label={t('designer.moveDown')} disabled={index === count - 1} onClick={() => onMove(1)} />
          </Tooltip>
          <Tooltip title={t('designer.remove')}>
            <Button size="small" danger icon={<DeleteOutlined />} aria-label={t('designer.removeStep', { n: index + 1 })} onClick={onRemove} />
          </Tooltip>
        </Space>
      }
    >
      <Row gutter={12}>
        <Col xs={24} md={6}>
          <Field label={t('definition.stepKey')} id={`${id}-key`}>
            <Input id={`${id}-key`} value={step.stepKey} maxLength={64} onChange={(e) => patch({ stepKey: e.target.value })} />
          </Field>
        </Col>
        <Col xs={24} md={9}>
          <Field label={t('designer.nameVi')} id={`${id}-vi`}>
            <Input id={`${id}-vi`} value={step.nameVi} maxLength={200} onChange={(e) => patch({ nameVi: e.target.value })} />
          </Field>
        </Col>
        <Col xs={24} md={9}>
          <Field label={t('designer.nameEn')} id={`${id}-en`}>
            <Input id={`${id}-en`} value={step.nameEn ?? ''} maxLength={200} onChange={(e) => patch({ nameEn: e.target.value })} />
          </Field>
        </Col>
        <Col xs={24} md={8}>
          <Field label={t('designer.stepType')} id={`${id}-type`} help={t(`designer.stepTypeHelp.${type}`)}>
            <Select<StepType>
              id={`${id}-type`}
              value={type}
              onChange={changeType}
              options={types.map((x) => ({ value: x, label: t(`designer.stepTypes.${x}`) }))}
              style={{ width: '100%' }}
            />
          </Field>
        </Col>
        {type !== 'FYI' && type !== 'PARALLEL' ? (
          <Col xs={24} md={8}>
            <Field label={t('definition.allowReturn')} id={`${id}-ret`}>
              <Switch id={`${id}-ret`} checked={step.allowReturn} onChange={(v) => patch({ allowReturn: v })} />
            </Field>
          </Col>
        ) : null}
        {hasApprovalPermission(step) ? (
          <Col xs={24} md={8}>
            <Field
              label={t('designer.permission')}
              id={`${id}-perm`}
              help={
                defaultPermission
                  ? t('designer.permissionHelp', { code: defaultPermission })
                  : t('designer.permissionHelpNone')
              }
            >
              <PermissionPicker
                id={`${id}-perm`}
                value={step.permission ?? undefined}
                onChange={(v) => patch({ permission: v || null })}
                placeholder={defaultPermission ?? t('designer.permissionNone')}
              />
            </Field>
          </Col>
        ) : null}
      </Row>

      {type === 'PARALLEL' ? (
        <BranchesEditor
          branches={step.branches ?? []}
          onChange={(branches) => patch({ branches })}
          root={root}
          conditionFields={conditionFields}
          allowsAutoApprove={allowsAutoApprove}
          defaultPermission={defaultPermission}
        />
      ) : (
        <>
          <ResolverEditor
            label={t('designer.approvers')}
            value={step.resolver ?? emptyResolver()}
            onChange={(resolver) => patch({ resolver })}
          />
          {(step.extraResolvers ?? []).map((r, i) => (
            <Space key={i} align="start" style={{ width: '100%' }}>
              <ResolverEditor
                label={t('designer.extraApprovers', { n: i + 1 })}
                value={r}
                onChange={(next) => patch({ extraResolvers: (step.extraResolvers ?? []).map((x, j) => (j === i ? next : x)) })}
              />
              <Button
                size="small"
                danger
                icon={<DeleteOutlined />}
                aria-label={t('designer.removeExtra', { n: i + 1 })}
                onClick={() => patch({ extraResolvers: (step.extraResolvers ?? []).filter((_, j) => j !== i) })}
                style={{ marginTop: 28 }}
              />
            </Space>
          ))}
          {type !== 'SINGLE' ? (
            <Button
              size="small"
              type="dashed"
              icon={<PlusOutlined />}
              onClick={() => patch({ extraResolvers: [...(step.extraResolvers ?? []), emptyResolver('ROLE_IN_SCOPE')] })}
              style={{ marginBottom: 8 }}
            >
              {t('designer.addExtra')}
            </Button>
          ) : null}
        </>
      )}

      <ConditionsEditor
        value={step.skipIf ?? []}
        onChange={(skipIf) => patch({ skipIf })}
        fields={[...BUILT_IN_FIELDS, ...conditionFields]}
      />

      {type !== 'FYI' && type !== 'PARALLEL' ? (
        <Row gutter={12}>
          <Col xs={24} md={6}>
            <Field label={t('designer.slaHours')} id={`${id}-sla`} help={t('designer.slaHelp')}>
              <InputNumber
                id={`${id}-sla`}
                min={1}
                max={2000}
                value={step.slaHours ?? null}
                onChange={(v) => patch(v == null ? { slaHours: null, reminderHours: null, onBreach: null } : { slaHours: v })}
                style={{ width: '100%' }}
              />
            </Field>
          </Col>
          <Col xs={24} md={9}>
            <Field label={t('designer.reminders')} id={`${id}-rem`} help={t('designer.remindersHelp')}>
              <Input
                id={`${id}-rem`}
                disabled={step.slaHours == null}
                value={(step.reminderHours ?? []).join(', ')}
                onChange={(e) => patch({ reminderHours: parseHours(e.target.value) })}
                placeholder="4, 8"
              />
            </Field>
          </Col>
          <Col xs={24} md={9}>
            <Field label={t('designer.onBreach')} id={`${id}-breach`}>
              <Select<BreachAction>
                id={`${id}-breach`}
                disabled={step.slaHours == null}
                value={step.onBreach ?? 'NONE'}
                onChange={(v) => patch({ onBreach: v })}
                options={BREACH_ACTIONS.filter((a) => a !== 'AUTO_APPROVE' || allowsAutoApprove).map((a) => ({
                  value: a,
                  label: t(`designer.breach.${a}`),
                }))}
                style={{ width: '100%' }}
              />
            </Field>
          </Col>
        </Row>
      ) : null}
    </Card>
  );
}

/**
 * CORE-P2-31: the permission a step's approval exercises, picked from the permission catalogue (empty = the process
 * type's). Without `core.permission.view` the catalogue cannot be listed, so the code is typed instead.
 */
function PermissionPicker({
  id,
  value,
  onChange,
  placeholder,
}: {
  id: string;
  value: string | undefined;
  onChange: (code: string | undefined) => void;
  placeholder: string;
}) {
  const { i18n } = useTranslation('core-workflow');
  const canList = usePermission(P.PERMISSION_VIEW);
  const catalogue = useQuery({ ...permissionCatalogueOptions(false), enabled: canList });
  if (!canList || catalogue.isError) {
    return <Input id={id} value={value ?? ''} allowClear placeholder={placeholder} onChange={(e) => onChange(e.target.value.trim() || undefined)} />;
  }
  const options = (catalogue.data ?? []).map((p) => ({
    value: p.code,
    label: `${p.code} – ${localizedName({ nameVi: p.nameVi, nameEn: p.nameEn }, i18n.language)}`,
  }));
  // a code saved earlier that the catalogue no longer lists stays visible
  if (value && !options.some((o) => o.value === value)) options.unshift({ value, label: value });
  return (
    <Select
      id={id}
      showSearch
      allowClear
      optionFilterProp="label"
      loading={catalogue.isLoading}
      value={value}
      placeholder={placeholder}
      onChange={(v?: string) => onChange(v ?? undefined)}
      options={options}
      style={{ width: '100%' }}
    />
  );
}

/** One approver rule: resolver type and its parameters. */
export function ResolverEditor({
  label,
  value,
  onChange,
}: {
  label: string;
  value: ApproverResolver;
  onChange: (r: ApproverResolver) => void;
}) {
  const { t } = useTranslation('core-workflow');
  const id = useId();
  const params = RESOLVER_PARAMS[value.type] ?? [];
  const setParam = (k: string, v: string) => onChange({ ...value, params: { ...value.params, [k]: v } });
  return (
    <Row gutter={12} style={{ flex: 1 }}>
      <Col xs={24} md={params.length ? 10 : 24}>
        <Field label={label} id={`${id}-type`}>
          <Select
            id={`${id}-type`}
            value={value.type}
            onChange={(type) => onChange({ type, params: {} })}
            options={DESIGNER_RESOLVERS.map((r) => ({ value: r, label: t(`definition.resolverType.${r}`, { defaultValue: r }) }))}
            style={{ width: '100%' }}
          />
        </Field>
      </Col>
      {params.map((p) => (
        <Col xs={24} md={14} key={p}>
          <Field label={t(`designer.param.${p}`, { defaultValue: p })} id={`${id}-${p}`}>
            {p === 'userId' ? (
              <UserPicker id={`${id}-${p}`} value={value.params[p] || undefined} onChange={(v) => setParam(p, v ?? '')} />
            ) : p === 'levels' ? (
              <InputNumber
                id={`${id}-${p}`}
                min={1}
                max={10}
                value={value.params[p] ? Number(value.params[p]) : null}
                onChange={(v) => setParam(p, v == null ? '' : String(v))}
              />
            ) : (
              <Input id={`${id}-${p}`} value={value.params[p] ?? ''} onChange={(e) => setParam(p, e.target.value)} />
            )}
          </Field>
        </Col>
      ))}
    </Row>
  );
}

/** "Skip this step when…" rows; every row must hold. */
function ConditionsEditor({
  value,
  onChange,
  fields,
}: {
  value: StepCondition[];
  onChange: (c: StepCondition[]) => void;
  fields: string[];
}) {
  const { t } = useTranslation('core-workflow');
  const id = useId();
  const set = (i: number, c: Partial<StepCondition>) => onChange(value.map((x, j) => (j === i ? { ...x, ...c } : x)));
  return (
    <div style={{ marginBottom: 8 }}>
      <Typography.Text strong id={`${id}-h`}>
        {t('designer.skipIf')}
      </Typography.Text>
      <Typography.Paragraph type="secondary" style={{ fontSize: 12, marginBottom: 4 }}>
        {t('designer.skipIfHelp')}
      </Typography.Paragraph>
      {value.map((c, i) => {
        const noValue = c.op === 'EMPTY' || c.op === 'NOT_EMPTY';
        return (
          <Space key={i} wrap style={{ marginBottom: 4 }} role="group" aria-label={t('designer.conditionN', { n: i + 1 })}>
            <Select
              aria-label={t('designer.conditionField')}
              value={c.field}
              onChange={(field) => set(i, { field })}
              options={fields.map((f) => ({ value: f, label: t(`designer.field.${f}`, { defaultValue: f }) }))}
              style={{ minWidth: 180 }}
            />
            <Select<ConditionOp>
              aria-label={t('designer.conditionOp')}
              value={c.op}
              onChange={(op) => set(i, { op, values: op === 'EMPTY' || op === 'NOT_EMPTY' ? [] : c.values })}
              options={CONDITION_OPS.map((o) => ({ value: o, label: t(`designer.op.${o}`) }))}
              style={{ minWidth: 140 }}
            />
            {!noValue ? (
              <Input
                aria-label={t('designer.conditionValues')}
                placeholder={t('designer.conditionValuesHint')}
                value={c.values.join(', ')}
                onChange={(e) => set(i, { values: e.target.value.split(',').map((x) => x.trim()).filter(Boolean) })}
                style={{ minWidth: 200 }}
              />
            ) : null}
            <Button
              size="small"
              danger
              icon={<DeleteOutlined />}
              aria-label={t('designer.removeCondition', { n: i + 1 })}
              onClick={() => onChange(value.filter((_, j) => j !== i))}
            />
          </Space>
        );
      })}
      <div>
        <Button
          size="small"
          type="dashed"
          icon={<PlusOutlined />}
          onClick={() => onChange([...value, { field: fields[0] ?? 'legalEntityId', op: 'EQ', values: [] }])}
        >
          {t('designer.addCondition')}
        </Button>
      </div>
    </div>
  );
}

function BranchesEditor({
  branches,
  onChange,
  root,
  conditionFields,
  allowsAutoApprove,
  defaultPermission,
}: {
  branches: StepBranch[];
  onChange: (b: StepBranch[]) => void;
  root: StepTemplate[];
  conditionFields: string[];
  allowsAutoApprove: boolean;
  defaultPermission?: string | null;
}) {
  const { t } = useTranslation('core-workflow');
  const id = useId();
  const set = (i: number, b: Partial<StepBranch>) => onChange(branches.map((x, j) => (j === i ? { ...x, ...b } : x)));
  const addBranch = () => {
    const keys = allKeys(root);
    let n = branches.length + 1;
    while (keys.includes(`branch:br${n}`)) n++;
    const first = newStep(keys);
    onChange([...branches, { branchKey: `br${n}`, nameVi: `${t('designer.branch')} ${n}`, steps: [{ ...first, stepKey: `br${n}s1` }] }]);
  };
  return (
    <div style={{ marginBottom: 8 }}>
      <Typography.Paragraph type="secondary" style={{ fontSize: 12 }}>
        {t('designer.parallelHelp')}
      </Typography.Paragraph>
      <Row gutter={[12, 12]}>
        {branches.map((b, i) => (
          <Col xs={24} lg={12} key={i}>
            <Card
              size="small"
              title={`${t('designer.branch')} ${i + 1}${b.nameVi ? ` – ${b.nameVi}` : ''}`}
              extra={
                <Button
                  size="small"
                  danger
                  icon={<DeleteOutlined />}
                  aria-label={t('designer.removeBranch', { n: i + 1 })}
                  disabled={branches.length <= 2}
                  onClick={() => onChange(branches.filter((_, j) => j !== i))}
                />
              }
            >
              <Row gutter={8}>
                <Col span={10}>
                  <Field label={t('designer.branchKey')} id={`${id}-${i}-k`}>
                    <Input id={`${id}-${i}-k`} value={b.branchKey} maxLength={64} onChange={(e) => set(i, { branchKey: e.target.value })} />
                  </Field>
                </Col>
                <Col span={14}>
                  <Field label={t('designer.nameVi')} id={`${id}-${i}-n`}>
                    <Input id={`${id}-${i}-n`} value={b.nameVi} maxLength={200} onChange={(e) => set(i, { nameVi: e.target.value })} />
                  </Field>
                </Col>
              </Row>
              <StepsEditor
                value={b.steps}
                onChange={(steps) => set(i, { steps })}
                conditionFields={conditionFields}
                allowsAutoApprove={allowsAutoApprove}
                defaultPermission={defaultPermission}
                nested
                allSteps={root}
              />
            </Card>
          </Col>
        ))}
      </Row>
      <Button size="small" type="dashed" icon={<PlusOutlined />} onClick={addBranch} style={{ marginTop: 8 }}>
        {t('designer.addBranch')}
      </Button>
    </div>
  );
}
