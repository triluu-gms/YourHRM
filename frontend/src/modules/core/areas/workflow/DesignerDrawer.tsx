import { useMemo, useState } from 'react';
import { Alert, Button, Card, Form, Input, InputNumber, Select, Space, Switch, Tag, Typography } from 'antd';
import { EyeOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, useFeedback } from '@/shared/components';
import { localizedName } from '@/shared/format';
import { processTypesQuery, usePreview, useSaveDraft } from './queries';
import { parseConditions } from './PublishDefinitionDrawer';
import { StepsEditor } from './StepsEditor';
import { UserPicker, useChainReason } from './common';
import { cleanStep, effectivePermission, newStep, validateDesign, type DesignError } from './designer';
import type { Conditions, DefinitionView, PreviewResult, ResolvedStep, ResolverFailurePolicy, StepTemplate, VersionView } from './api';
import './i18n';

const FALLBACKS: ResolverFailurePolicy[] = ['SKIP', 'ESCALATE_UP', 'LE_HR_ADMIN', 'FAIL'];
const CODE_PATTERN = /^[A-Za-z0-9_.-]{1,64}$/;

interface FormValues {
  processTypeCode: string;
  code: string;
  nameVi: string;
  nameEn?: string;
  matchPriority?: number;
  onResolverFailure: ResolverFailurePolicy;
  reresolveOnOrgChange: boolean;
  conditions?: string;
}

function latestVersion(definition: DefinitionView | undefined): VersionView | undefined {
  return definition?.versions.reduce<VersionView | undefined>((a, b) => (!a || b.versionNo > a.versionNo ? b : a), undefined);
}

function hasConditions(c: Conditions | undefined): boolean {
  if (!c) return false;
  return (
    c.legalEntityIds.length + c.orgUnitIds.length + c.locationIds.length + c.employeeCategoryIds.length + (c.gradeIds?.length ?? 0) > 0 ||
    Object.keys(c.fields).length > 0
  );
}

/**
 * The no-code workflow designer (BR-CORE-051): edits the steps of a definition as a draft version, previews who
 * would approve a sample request today, and saves the draft. Publishing (with an activation date) happens on the
 * definition page; running requests keep the version they started with.
 */
export function DesignerDrawer(props: DesignerProps) {
  // a fresh editor (form, steps, preview) every time the drawer opens
  return <DesignerDrawerBody key={props.open ? `open:${props.definition?.id ?? 'new'}` : 'closed'} {...props} />;
}

interface DesignerProps {
  open: boolean;
  onClose: () => void;
  /** Prefills from the latest version of this definition (a new draft of it); else a new definition. */
  definition?: DefinitionView;
  onSaved?: (saved: DefinitionView) => void;
}

function DesignerDrawerBody({ open, onClose, definition, onSaved }: DesignerProps) {
  const { t, i18n } = useTranslation('core-workflow');
  const fb = useFeedback();
  const [form] = Form.useForm<FormValues>();
  const processTypeCode = Form.useWatch('processTypeCode', form);
  const version = latestVersion(definition);
  const [initialValues] = useState<Partial<FormValues>>(() => ({
    processTypeCode: definition?.processTypeCode,
    code: definition?.code,
    nameVi: definition?.nameVi,
    nameEn: definition?.nameEn ?? undefined,
    matchPriority: definition?.matchPriority ?? 100,
    onResolverFailure: (version?.onResolverFailure as ResolverFailurePolicy) ?? 'ESCALATE_UP',
    reresolveOnOrgChange: version?.reresolveOnOrgChange ?? false,
    conditions: hasConditions(version?.conditions) ? JSON.stringify(version!.conditions, null, 2) : '',
  }));
  const [steps, setSteps] = useState<StepTemplate[]>(() => (version ? version.steps : [newStep([])]));
  const [errors, setErrors] = useState<DesignError[]>([]);
  const [requester, setRequester] = useState<UUID | undefined>();
  const [sampleValues, setSampleValues] = useState('');
  const save = useSaveDraft();
  const preview = usePreview();
  const processTypes = useQuery({ ...processTypesQuery, enabled: open });
  const pt = processTypes.data?.find((p) => p.code === processTypeCode);
  const ctx = useMemo(() => ({ conditionFields: pt?.conditionFields ?? [], allowsAutoApprove: pt?.allowsAutoApprove ?? false }), [pt]);

  const errorText = (e: DesignError) => t(`designer.error.${e.code}`, { ...e.values });

  const check = (): StepTemplate[] | null => {
    const found = validateDesign(steps, ctx);
    setErrors(found);
    return found.length === 0 ? steps.map(cleanStep) : null;
  };

  const runPreview = async () => {
    const clean = check();
    if (!clean || !processTypeCode) return;
    let values: Record<string, unknown> = {};
    if (sampleValues.trim()) {
      try {
        values = JSON.parse(sampleValues) as Record<string, unknown>;
      } catch {
        setErrors([{ path: 'preview', code: 'sampleJson' }]);
        return;
      }
    }
    try {
      await preview.mutateAsync({
        processTypeCode,
        steps: clean,
        onResolverFailure: form.getFieldValue('onResolverFailure') as ResolverFailurePolicy,
        requesterUserId: requester ?? null,
        conditionValues: values,
      });
    } catch {
      /* shown by the alert below */
    }
  };

  const submit = async () => {
    let values: FormValues;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    const clean = check();
    if (!clean) return;
    const conditions = parseConditions(values.conditions, t);
    if ('error' in conditions) {
      form.setFields([{ name: 'conditions', errors: [conditions.error] }]);
      return;
    }
    try {
      const saved = await save.mutateAsync({
        processTypeCode: values.processTypeCode,
        code: values.code.trim(),
        nameVi: values.nameVi.trim(),
        nameEn: values.nameEn?.trim() || null,
        matchPriority: values.matchPriority ?? null,
        conditions: conditions.conditions,
        steps: clean,
        onResolverFailure: values.onResolverFailure,
        reresolveOnOrgChange: values.reresolveOnOrgChange,
      });
      fb.done(t('designer.saved'));
      onSaved?.(saved);
      onClose();
    } catch {
      /* FormDrawer shows the problem */
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={definition ? t('designer.titleVersion', { code: definition.code }) : t('designer.title')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
      submitLabel={t('designer.saveDraft')}
      width={960}
    >
      <Typography.Paragraph type="secondary">{t('designer.hint')}</Typography.Paragraph>
      <Form<FormValues> form={form} layout="vertical" requiredMark="optional" initialValues={initialValues}>
        <Space wrap align="start" style={{ width: '100%' }}>
          <Form.Item name="processTypeCode" label={t('publish.processType')} rules={[{ required: true, message: t('publish.processTypeRequired') }]}>
            <Select
              showSearch
              optionFilterProp="label"
              disabled={!!definition}
              loading={processTypes.isLoading}
              style={{ minWidth: 320 }}
              options={(processTypes.data ?? []).map((p) => ({
                value: p.code,
                label: `${localizedName({ nameVi: p.nameVi, nameEn: p.nameEn }, i18n.language) || p.code} (${p.code})`,
              }))}
            />
          </Form.Item>
          <Form.Item
            name="code"
            label={t('publish.code')}
            rules={[
              { required: true, whitespace: true, message: t('publish.codeRequired') },
              { pattern: CODE_PATTERN, message: t('publish.codePattern') },
            ]}
          >
            <Input maxLength={64} disabled={!!definition} />
          </Form.Item>
          <Form.Item name="matchPriority" label={t('publish.matchPriority')}>
            <InputNumber min={0} max={10000} />
          </Form.Item>
        </Space>
        <Space wrap align="start" style={{ width: '100%' }}>
          <Form.Item name="nameVi" label={t('publish.nameVi')} rules={[{ required: true, whitespace: true, message: t('publish.nameViRequired') }]}>
            <Input maxLength={200} style={{ minWidth: 280 }} />
          </Form.Item>
          <Form.Item name="nameEn" label={t('publish.nameEn')}>
            <Input maxLength={200} style={{ minWidth: 280 }} />
          </Form.Item>
        </Space>
        <Space wrap align="start" style={{ width: '100%' }}>
          <Form.Item name="onResolverFailure" label={t('publish.onResolverFailure')}>
            <Select options={FALLBACKS.map((f) => ({ value: f, label: t(`definition.fallback.${f}`) }))} style={{ width: 320 }} />
          </Form.Item>
          <Form.Item
            name="reresolveOnOrgChange"
            label={t('designer.reresolve')}
            valuePropName="checked"
            extra={t('designer.reresolveHelp')}
          >
            <Switch />
          </Form.Item>
        </Space>
        <Form.Item name="conditions" label={t('publish.conditions')} extra={t('publish.conditionsHint')}>
          <Input.TextArea rows={3} style={{ fontFamily: 'monospace' }} />
        </Form.Item>
      </Form>

      <Typography.Title level={5}>{t('definition.steps')}</Typography.Title>
      {errors.length > 0 ? (
        <Alert
          type="error"
          showIcon
          role="alert"
          style={{ marginBottom: 12 }}
          message={t('designer.errorsTitle', { count: errors.length })}
          description={
            <ul style={{ paddingLeft: 16, margin: 0 }}>
              {errors.map((e, i) => (
                <li key={i}>{errorText(e)}</li>
              ))}
            </ul>
          }
        />
      ) : null}
      <StepsEditor
        value={steps}
        onChange={setSteps}
        conditionFields={ctx.conditionFields}
        allowsAutoApprove={ctx.allowsAutoApprove}
        defaultPermission={pt?.approvalPermission ?? null}
      />

      <Card size="small" title={t('designer.preview')} style={{ marginTop: 16 }}>
        <Typography.Paragraph type="secondary" style={{ fontSize: 12 }}>
          {t('designer.previewHint')}
        </Typography.Paragraph>
        <Space wrap align="end" style={{ width: '100%' }}>
          <div style={{ minWidth: 280 }}>
            <label htmlFor="designer-preview-requester" style={{ display: 'block', marginBottom: 4 }}>
              {t('designer.previewRequester')}
            </label>
            <UserPicker id="designer-preview-requester" value={requester} onChange={(v) => setRequester(v)} />
          </div>
          <div style={{ minWidth: 280 }}>
            <label htmlFor="designer-preview-values" style={{ display: 'block', marginBottom: 4 }}>
              {t('designer.previewValues')}
            </label>
            <Input
              id="designer-preview-values"
              placeholder='{"leaveType":"ANNUAL"}'
              value={sampleValues}
              onChange={(e) => setSampleValues(e.target.value)}
              style={{ fontFamily: 'monospace' }}
            />
          </div>
          <Button icon={<EyeOutlined />} onClick={() => void runPreview()} loading={preview.isPending} disabled={!processTypeCode}>
            {t('designer.runPreview')}
          </Button>
        </Space>
        {preview.data ? <PreviewView result={preview.data} steps={steps} defaultPermission={pt?.approvalPermission ?? null} /> : null}
        {preview.error ? <Alert type="error" showIcon style={{ marginTop: 8 }} message={String((preview.error as Error).message)} /> : null}
      </Card>
    </FormDrawer>
  );
}

/** The resolved chain of a preview, steps and branches with the approvers' names. */
export function PreviewView({
  result,
  steps = [],
  defaultPermission = null,
}: {
  result: PreviewResult;
  /** The design previewed: shows the permission each step's approval exercises (CORE-P2-31). */
  steps?: StepTemplate[];
  defaultPermission?: string | null;
}) {
  const { t, i18n } = useTranslation('core-workflow');
  const reason = useChainReason();
  if (result.error) {
    return <Alert type="warning" showIcon style={{ marginTop: 8 }} message={t('designer.previewFailed')} description={result.error} />;
  }
  const names = (ids: UUID[]) => ids.map((id) => result.userNames[id] ?? id).join(', ');
  const byKey = new Map<string, StepTemplate>();
  for (const s of steps) {
    byKey.set(s.stepKey, s);
    for (const b of s.branches ?? []) for (const bs of b.steps) byKey.set(bs.stepKey, bs);
  }
  const permissionOf = (stepKey: string) => {
    const design = byKey.get(stepKey);
    return design ? effectivePermission(design, defaultPermission) : null;
  };
  const line = (s: ResolvedStep, label: string) => (
    <li key={label}>
      <Typography.Text strong>{label}</Typography.Text> {localizedName({ nameVi: s.nameVi, nameEn: s.nameEn }, i18n.language)}{' '}
      {s.stepType && s.stepType !== 'SINGLE' ? <Tag>{t(`designer.stepTypes.${s.stepType}`, { defaultValue: s.stepType })}</Tag> : null}
      {s.via === 'SKIPPED' ? (
        <Tag color="default">{t('designer.skipped')}</Tag>
      ) : s.stepType === 'PARALLEL' ? null : (
        <span>: {names(s.approvers) || '—'}</span>
      )}
      {s.via !== 'SKIPPED' && permissionOf(s.stepKey) ? (
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {' '}
          · {t('designer.permissionShort', { code: permissionOf(s.stepKey) })}
        </Typography.Text>
      ) : null}
      {s.reason ? (
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {' '}
          ({reason(s.reason)})
        </Typography.Text>
      ) : null}
      {s.branches?.length ? (
        <ul>
          {s.branches.map((b) => (
            <li key={b.branchKey}>
              <Typography.Text>{localizedName({ nameVi: b.nameVi, nameEn: b.nameEn }, i18n.language)}</Typography.Text>
              <ul>{b.steps.map((bs, j) => line(bs, `${j + 1}.`))}</ul>
            </li>
          ))}
        </ul>
      ) : null}
    </li>
  );
  return (
    <ol style={{ marginTop: 8, paddingLeft: 20 }} aria-label={t('designer.preview')} data-testid="designer-preview">
      {result.chain.map((s) => line(s, `${t('designer.step')} ${s.stepNo}:`))}
    </ol>
  );
}
