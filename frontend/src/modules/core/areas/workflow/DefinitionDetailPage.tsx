import { useState } from 'react';
import { Button, Card, Collapse, DatePicker, Modal, Result, Skeleton, Space, Table, Tag, Typography } from 'antd';
import { CheckOutlined, NodeIndexOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDateTime, formatValidity, localizedName } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import { definitionQuery, processTypesQuery, useDefinitionStatus, useDeleteDraft, usePublishDraft } from './queries';
import { effectivePermission } from './designer';
import { WorkflowStatusTag } from './common';
import { PublishDefinitionDrawer } from './PublishDefinitionDrawer';
import { DesignerDrawer } from './DesignerDrawer';
import type { Conditions, DefinitionView, StepTemplate, VersionView } from './api';
import './i18n';

/** One workflow definition with every version: applicability, fallback policy and steps (US-CORE-050/051). */
export function DefinitionDetailPage({ definitionId }: { definitionId: string }) {
  const { t, i18n } = useTranslation('core-workflow');
  const query = useQuery(definitionQuery(definitionId));
  const [publishing, setPublishing] = useState(false);
  const [designing, setDesigning] = useState(false);
  const fb = useFeedback();
  const status = useDefinitionStatus();

  const processTypes = useQuery(processTypesQuery);
  const definition = query.data;
  const defaultPermission = processTypes.data?.find((p) => p.code === definition?.processTypeCode)?.approvalPermission ?? null;
  if (query.isLoading) return <Skeleton active />;
  if (query.error || !definition) {
    return <Result status="404" title={t('instance.notFound')} extra={query.error ? <ProblemAlert error={query.error} /> : null} />;
  }

  const versions = [...definition.versions].sort((a, b) => b.versionNo - a.versionNo);

  return (
    <div>
      <PageHeader
        title={t('definition.title', { code: definition.code })}
        subTitle={localizedName({ nameVi: definition.nameVi, nameEn: definition.nameEn }, i18n.language)}
        breadcrumb={[{ label: t('definition.breadcrumb'), to: '/core/workflow-definitions' }, { label: definition.code }]}
        extra={
          <PermissionGate anyOf={P.WORKFLOW_DEFINITION_MANAGE}>
            <Space wrap>
              <Button type="primary" icon={<NodeIndexOutlined />} onClick={() => setDesigning(true)}>
                {t('designer.newVersion')}
              </Button>
              <Button icon={<PlusOutlined />} onClick={() => setPublishing(true)}>
                {t('definition.newVersion')}
              </Button>
              <ConfirmButton
                loading={status.isPending}
                onConfirm={async () => {
                  const next = definition.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE';
                  try {
                    await status.mutateAsync({ definitionId: definition.id, status: next });
                    fb.done(t(next === 'ACTIVE' ? 'designer.activated' : 'designer.deactivated'));
                  } catch (error) {
                    fb.failed(error);
                  }
                }}
              >
                {definition.status === 'ACTIVE' ? t('designer.deactivate') : t('designer.activate')}
              </ConfirmButton>
            </Space>
          </PermissionGate>
        }
      />

      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <Card title={t('definition.overview')} size="small">
          <DescriptionList
            items={[
              { label: t('definitions.code'), value: <Typography.Text code>{definition.code}</Typography.Text> },
              { label: t('definitions.processType'), value: <Typography.Text code>{definition.processTypeCode}</Typography.Text> },
              { label: t('definitions.matchPriority'), value: definition.matchPriority },
              { label: t('definitions.status'), value: <WorkflowStatusTag status={definition.status} /> },
              { label: t('definitions.versions'), value: definition.versions.length },
            ]}
          />
        </Card>

        <Collapse
          defaultActiveKey={versions.length > 0 ? [versions[0]!.id] : []}
          items={versions.map((v) => ({
            key: v.id,
            label: (
              <Space size={8} wrap>
                <Typography.Text strong>{t('definition.version', { versionNo: v.versionNo })}</Typography.Text>
                <WorkflowStatusTag status={v.status} />
                <Typography.Text type="secondary">{formatValidity(v.validFrom, v.validTo, '…')}</Typography.Text>
              </Space>
            ),
            children: <VersionPanel version={v} definition={definition} defaultPermission={defaultPermission} />,
          }))}
        />
      </Space>

      <PublishDefinitionDrawer open={publishing} onClose={() => setPublishing(false)} definition={definition} />
      <DesignerDrawer open={designing} onClose={() => setDesigning(false)} definition={definition} />
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ version

function VersionPanel({
  version,
  definition,
  defaultPermission,
}: {
  version: VersionView;
  definition: DefinitionView;
  defaultPermission: string | null;
}) {
  const { t } = useTranslation('core-workflow');
  const [showRaw, setShowRaw] = useState(false);
  return (
    <Space direction="vertical" size={12} style={{ width: '100%' }}>
      {version.status === 'DRAFT' ? (
        <PermissionGate anyOf={P.WORKFLOW_DEFINITION_MANAGE}>
          <DraftActions definition={definition} version={version} />
        </PermissionGate>
      ) : null}
      <DescriptionList
        size="small"
        items={[
          { label: t('definition.versionNo'), value: version.versionNo },
          { label: t('definition.validity'), value: formatValidity(version.validFrom, version.validTo, '…') },
          {
            label: t('definition.onResolverFailure'),
            value: t(`definition.fallback.${version.onResolverFailure}`, { defaultValue: version.onResolverFailure }),
          },
          { label: t('designer.reresolve'), value: version.reresolveOnOrgChange ? t('designer.yes') : t('designer.no') },
          ...(version.publishedAt ? [{ label: t('designer.publishedAt'), value: formatDateTime(version.publishedAt) }] : []),
        ]}
      />

      <Card type="inner" size="small" title={t('definition.conditions')}>
        <ConditionsView conditions={version.conditions} />
      </Card>

      <Card
        type="inner"
        size="small"
        title={t('definition.steps')}
        extra={
          <Button type="link" size="small" onClick={() => setShowRaw((s) => !s)}>
            {showRaw ? t('definition.hideRaw') : t('definition.showRaw')}
          </Button>
        }
      >
        <StepsTable steps={version.steps} defaultPermission={defaultPermission} />
        {showRaw ? (
          <Typography.Paragraph code style={{ whiteSpace: 'pre-wrap', marginTop: 12 }} data-testid="definition-raw">
            {JSON.stringify({ conditions: version.conditions, steps: version.steps, onResolverFailure: version.onResolverFailure }, null, 2)}
          </Typography.Paragraph>
        ) : null}
      </Card>
    </Space>
  );
}

function ConditionsView({ conditions }: { conditions: Conditions }) {
  const { t } = useTranslation('core-workflow');
  const groups: { key: string; label: string; values: string[] }[] = [
    { key: 'le', label: t('definition.legalEntityIds'), values: conditions.legalEntityIds },
    { key: 'ou', label: t('definition.orgUnitIds'), values: conditions.orgUnitIds },
    { key: 'loc', label: t('definition.locationIds'), values: conditions.locationIds },
    { key: 'cat', label: t('definition.employeeCategoryIds'), values: conditions.employeeCategoryIds },
    ...Object.entries(conditions.fields).map(([field, values]) => ({
      key: `f:${field}`,
      label: `${t('definition.fields')} · ${field}`,
      values,
    })),
  ].filter((g) => g.values.length > 0);

  if (groups.length === 0) return <Typography.Text type="secondary">{t('definition.conditionsNone')}</Typography.Text>;
  return (
    <Space direction="vertical" size={4}>
      {groups.map((g) => (
        <div key={g.key}>
          <Typography.Text type="secondary">{g.label}: </Typography.Text>
          <Space size={[4, 4]} wrap>
            {g.values.map((v) => (
              <Tag key={v}>{v}</Tag>
            ))}
          </Space>
        </div>
      ))}
    </Space>
  );
}

/** CORE-P2-31: the permission a step's approval exercises, marked when it comes from the process type. */
function PermissionCell({ step, defaultPermission }: { step: StepTemplate; defaultPermission: string | null }) {
  const { t } = useTranslation('core-workflow');
  const code = effectivePermission(step, defaultPermission);
  if (!code) return null;
  return (
    <span>
      <Typography.Text code>{code}</Typography.Text>
      {step.permission ? null : (
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {' '}
          ({t('designer.permissionFromType')})
        </Typography.Text>
      )}
    </span>
  );
}

function StepsTable({ steps, defaultPermission }: { steps: StepTemplate[]; defaultPermission: string | null }) {
  const { t, i18n } = useTranslation('core-workflow');
  return (
    <Table<StepTemplate>
      size="small"
      rowKey="stepKey"
      pagination={false}
      dataSource={steps}
      columns={[
        { title: t('definition.stepNo'), key: 'no', width: 50, render: (_, _step, index) => index + 1 },
        { title: t('definition.stepKey'), dataIndex: 'stepKey', render: (k: string) => <Typography.Text code>{k}</Typography.Text> },
        { title: t('definition.stepName'), key: 'name', render: (_, step) => localizedName({ nameVi: step.nameVi, nameEn: step.nameEn }, i18n.language) },
        {
          title: t('designer.stepType'),
          key: 'type',
          render: (_, step) => t(`designer.stepTypes.${step.stepType ?? 'SINGLE'}`, { defaultValue: step.stepType ?? 'SINGLE' }),
        },
        {
          title: t('definition.resolver'),
          key: 'resolver',
          render: (_, step) =>
            step.stepType === 'PARALLEL' ? (
              <Space direction="vertical" size={2}>
                {(step.branches ?? []).map((b) => (
                  <span key={b.branchKey}>
                    <Typography.Text strong>{localizedName({ nameVi: b.nameVi, nameEn: b.nameEn }, i18n.language)}:</Typography.Text>{' '}
                    {b.steps.map((bs) => localizedName({ nameVi: bs.nameVi, nameEn: bs.nameEn }, i18n.language)).join(' → ')}
                  </span>
                ))}
              </Space>
            ) : (
              [step.resolver, ...(step.extraResolvers ?? [])]
                .filter((r) => r != null)
                .map((r) => t(`definition.resolverType.${r!.type}`, { defaultValue: r!.type }))
                .join(' + ')
            ),
        },
        {
          title: t('definition.resolverParams'),
          key: 'params',
          render: (_, step) => {
            const params = [step.resolver, ...(step.extraResolvers ?? [])].flatMap((r) => Object.entries(r?.params ?? {}));
            return params.length > 0 ? (
              <Space size={[4, 4]} wrap>
                {params.map(([k, v], i) => (
                  <Tag key={`${k}-${i}`}>
                    {k}={v}
                  </Tag>
                ))}
              </Space>
            ) : null;
          },
        },
        {
          title: t('designer.permission'),
          key: 'permission',
          render: (_, step) =>
            step.stepType === 'PARALLEL' ? (
              <Space direction="vertical" size={2}>
                {(step.branches ?? []).flatMap((b) =>
                  b.steps.map((bs) => <PermissionCell key={bs.stepKey} step={bs} defaultPermission={defaultPermission} />),
                )}
              </Space>
            ) : (
              <PermissionCell step={step} defaultPermission={defaultPermission} />
            ),
        },
        {
          title: t('designer.slaHours'),
          key: 'sla',
          render: (_, step) =>
            step.slaHours ? (
              <span>
                {t('designer.slaShort', { hours: step.slaHours })}
                {step.onBreach && step.onBreach !== 'NONE' ? ` · ${t(`designer.breach.${step.onBreach}`)}` : ''}
              </span>
            ) : null,
        },
        {
          title: t('designer.skipIf'),
          key: 'skip',
          render: (_, step) =>
            step.skipIf?.length ? (
              <Space size={[4, 4]} wrap>
                {step.skipIf.map((c, i) => (
                  <Tag key={i}>
                    {c.field} {t(`designer.op.${c.op}`)} {c.values.join(', ')}
                  </Tag>
                ))}
              </Space>
            ) : null,
        },
        {
          title: t('definition.allowReturn'),
          dataIndex: 'allowReturn',
          align: 'center',
          render: (v: boolean) => (v ? <CheckOutlined aria-label={t('definition.allowReturn')} /> : null),
        },
      ]}
    />
  );
}

/** Publish (from a date) or delete a draft version (BR-CORE-051). */
function DraftActions({ definition, version }: { definition: DefinitionView; version: VersionView }) {
  const { t } = useTranslation('core-workflow');
  const fb = useFeedback();
  const publish = usePublishDraft();
  const remove = useDeleteDraft();
  const [open, setOpen] = useState(false);
  const [date, setDate] = useState<Dayjs | null>(dayjs());
  return (
    <Space wrap>
      <Tag color="gold">{t('designer.draftNotice')}</Tag>
      <Button type="primary" onClick={() => setOpen(true)}>
        {t('designer.publishDraft')}
      </Button>
      <ConfirmButton
        danger
        loading={remove.isPending}
        onConfirm={async () => {
          try {
            await remove.mutateAsync({ definitionId: definition.id, versionId: version.id });
            fb.done(t('designer.draftDeleted'));
          } catch (error) {
            fb.failed(error);
          }
        }}
      >
        {t('designer.deleteDraft')}
      </ConfirmButton>
      <Modal
        open={open}
        title={t('designer.publishDraftTitle', { versionNo: version.versionNo })}
        okText={t('designer.publishDraft')}
        okButtonProps={{ disabled: !date }}
        confirmLoading={publish.isPending}
        onCancel={() => setOpen(false)}
        onOk={async () => {
          if (!date) return;
          try {
            await publish.mutateAsync({ definitionId: definition.id, versionId: version.id, validFrom: date.format(ISO_DATE) });
            fb.done(t('designer.published'));
            setOpen(false);
          } catch (error) {
            fb.failed(error);
          }
        }}
      >
        <Typography.Paragraph type="secondary">{t('designer.publishDraftHint')}</Typography.Paragraph>
        <label htmlFor="draft-valid-from" style={{ display: 'block', marginBottom: 4 }}>
          {t('publish.validFrom')}
        </label>
        <DatePicker id="draft-valid-from" format={DATE_FORMAT} value={date} onChange={setDate} />
      </Modal>
    </Space>
  );
}
