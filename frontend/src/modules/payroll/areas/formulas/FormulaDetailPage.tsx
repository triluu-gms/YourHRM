import { useState } from 'react';
import { Button, Space, Tag, Tooltip, Typography } from 'antd';
import { EditOutlined, PlusOutlined, WarningOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { PAY_NS, PayStatusTag, UsedByRuns, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { FormulaVersion } from './api';
import { useDeleteFormulaVersion, useFormula, usePublishFormulaVersion, useRetireFormulaVersion } from './queries';
import { DiagnosticList, FormulaEditor } from './FormulaEditor';
import { FormulaDrawer, PublishModal } from './forms';
import { FORMULAS_NS } from './i18n';
// Dev1 pay-p2 (BR-PAY-006): highlighting, trial and version compare
import { YflCode } from './ide/YflCode';
import { FormulaTrialDrawer } from './ide/FormulaTrialDrawer';
import { FormulaCompareModal } from './ide/FormulaCompareModal';
import { FORMULA_IDE_NS } from './ide/i18n';

/** One formula: its versions (draft → published → retired), each with its text, dependencies and compile errors. */
export function FormulaDetailPage({ formulaId }: { formulaId: UUID }) {
  const { t } = useTranslation();
  const { t: tf } = useTranslation(FORMULAS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const query = useFormula(formulaId);
  const canUpdate = usePermission(P.FORMULA_UPDATE);
  const remove = useDeleteFormulaVersion(formulaId);
  const publish = usePublishFormulaVersion(formulaId);
  const retire = useRetireFormulaVersion(formulaId);
  const [editingFormula, setEditingFormula] = useState(false);
  const [editor, setEditor] = useState<FormulaVersion | 'new' | null>(null);
  const [publishing, setPublishing] = useState<FormulaVersion | null>(null);
  const { t: ti } = useTranslation(FORMULA_IDE_NS);
  const [trying, setTrying] = useState(false);
  const [comparing, setComparing] = useState(false);
  const f = query.data?.formula;
  const versions = [...(query.data?.versions ?? [])].sort((a, b) => b.versionNo - a.versionNo);

  const act = async (fn: () => Promise<unknown>, done: string) => {
    try {
      await fn();
      fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={f ? `${f.code} – ${f.name}` : tf('formula.title')}
        breadcrumb={[{ label: tf('formula.title'), to: '/payroll/formulas' }, { label: f?.code ?? '…' }]}
        extra={
          f ? (
            <Space>
              <Button onClick={() => setComparing(true)}>{ti('compare.open')}</Button>
              <PermissionGate anyOf={P.FORMULA_TRIAL}>
                <Button onClick={() => setTrying(true)} disabled={versions.length === 0}>
                  {ti('trial.open')}
                </Button>
              </PermissionGate>
            <PermissionGate anyOf={P.FORMULA_UPDATE}>
              <Space>
                <Button icon={<EditOutlined />} onClick={() => setEditingFormula(true)}>
                  {t('action.edit')}
                </Button>
                <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditor('new')} disabled={f.status !== 'ACTIVE'}>
                  {tf('version.create')}
                </Button>
              </Space>
            </PermissionGate>
            </Space>
          ) : null
        }
      />
      {query.error ? <ProblemAlert error={query.error} /> : null}
      {f ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('field.code'), value: <code>{f.code}</code> },
              { label: t('field.name'), value: f.name },
              { label: tf('field.resultType'), value: tf(`resultType.${f.resultType}`) },
              { label: t('field.status'), value: <StatusTag status={f.status} /> },
            ]}
          />
          <DataTable<FormulaVersion>
            data={versions}
            isLoading={query.isLoading}
            locale={{ emptyText: tf('version.empty') }}
            expandable={{
              expandedRowRender: (v) => (
                <div>
                  <YflCode text={v.expression} style={{ marginBottom: 8 }} />
                  <DiagnosticList items={v.diagnostics} />
                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                    {tf('version.language', { version: v.languageVersion })} · SHA-256 {v.expressionSha256.slice(0, 12)}…
                  </Typography.Text>
                </div>
              ),
            }}
            columns={[
              { title: tp('common.versionNo'), dataIndex: 'versionNo', width: 90 },
              { title: tp('common.validity'), key: 'validity', render: (_, v) => <Validity from={v.validFrom} to={v.validTo} /> },
              {
                title: tf('version.dependencies'),
                key: 'deps',
                render: (_, v) => (
                  <Space size={[0, 4]} wrap>
                    {v.dependencies.map((d) => (
                      <Tag key={d}>{d}</Tag>
                    ))}
                  </Space>
                ),
              },
              {
                title: t('field.status'),
                key: 'status',
                render: (_, v) => (
                  <Space size={4}>
                    <PayStatusTag status={v.status} />
                    {v.diagnostics.length > 0 ? (
                      <Tooltip title={tf('version.hasErrors', { count: v.diagnostics.length })}>
                        <WarningOutlined style={{ color: '#d4380d' }} aria-label={tf('version.hasErrors', { count: v.diagnostics.length })} />
                      </Tooltip>
                    ) : null}
                  </Space>
                ),
              },
              { title: tp('usedBy.title'), key: 'usedBy', render: (_, v) => <UsedByRuns runs={v.usedBy} /> },
              { title: tf('version.publishedAt'), dataIndex: 'publishedAt', render: (d?: string | null) => formatDateTime(d) },
              ...(canUpdate
                ? [
                    {
                      title: t('field.actions'),
                      key: 'actions',
                      render: (_: unknown, v: FormulaVersion) =>
                        v.status === 'DRAFT' ? (
                          <Space size={4} wrap>
                            <Button size="small" onClick={() => setEditor(v)}>
                              {t('action.edit')}
                            </Button>
                            <Button size="small" type="primary" disabled={v.diagnostics.length > 0} onClick={() => setPublishing(v)}>
                              {tf('version.publish')}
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
                        ) : v.status === 'PUBLISHED' && v.usedBy.length === 0 ? (
                          <ConfirmButton
                            size="small"
                            danger
                            title={tf('version.retireConfirm')}
                            onConfirm={() => act(() => retire.mutateAsync({ versionId: v.id, version: v.version }), tf('version.retired'))}
                          >
                            {tf('version.retire')}
                          </ConfirmButton>
                        ) : null,
                    },
                  ]
                : []),
            ]}
          />
          {editingFormula ? <FormulaDrawer formula={f} onClose={() => setEditingFormula(false)} /> : null}
          {trying ? <FormulaTrialDrawer formula={f} versions={versions} onClose={() => setTrying(false)} /> : null}
          {comparing ? <FormulaCompareModal formula={f} versions={versions} onClose={() => setComparing(false)} /> : null}
          {editor ? <FormulaEditor formula={f} version={editor === 'new' ? undefined : editor} onClose={() => setEditor(null)} /> : null}
          {publishing ? (
            <PublishModal
              title={tf('version.publishTitle', { code: f.code, no: publishing.versionNo })}
              onClose={() => {
                publish.reset();
                setPublishing(null);
              }}
              submitting={publish.isPending}
              error={publish.error}
              onPublish={async (closeOpenEnded) => {
                await publish.mutateAsync({ versionId: publishing.id, version: publishing.version, closeOpenEnded });
                fb.done(tf('version.published'));
              }}
            />
          ) : null}
        </>
      ) : null}
    </div>
  );
}
