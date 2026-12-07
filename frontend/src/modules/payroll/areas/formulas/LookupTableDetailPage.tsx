import { useState } from 'react';
import { Button, Space, Table } from 'antd';
import { EditOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { PAY_NS, PayStatusTag, UsedByRuns, useName, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { LookupRow, LookupTable, LookupVersion } from './api';
import { useDeleteTableVersion, useLookupTable, usePublishTableVersion, useRetireTableVersion } from './queries';
import { LookupTableDrawer, LookupVersionDrawer } from './LookupTableForms';
import { PublishModal } from './forms';
import { FORMULAS_NS } from './i18n';

function RowsTable({ table, rows }: { table: LookupTable; rows: LookupRow[] }) {
  const { t: tf } = useTranslation(FORMULAS_NS);
  const columns =
    table.kind === 'BANDS'
      ? (['from', 'to', 'rate', 'fixed'] as const).map((c) => ({ title: tf(`tableVersion.${c}`), dataIndex: c, key: c }))
      : [
          ...table.keyTypes.map((_, i) => ({
            title: tf('table.keyN', { n: i + 1 }),
            key: `k${i}`,
            render: (_: unknown, r: LookupRow) => r.keys?.[i],
          })),
          { title: tf('tableVersion.value'), key: 'value', render: (_: unknown, r: LookupRow) => String(r.value ?? '') },
        ];
  return <Table size="small" pagination={rows.length > 20 ? { pageSize: 20 } : false} rowKey={(r) => String(r.rowNo)} dataSource={rows} columns={columns} />;
}

/** One lookup table: its versions and their rows. */
export function LookupTableDetailPage({ tableId }: { tableId: UUID }) {
  const { t } = useTranslation();
  const { t: tf } = useTranslation(FORMULAS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const name = useName();
  const fb = useFeedback();
  const query = useLookupTable(tableId);
  const canUpdate = usePermission(P.FORMULA_UPDATE);
  const remove = useDeleteTableVersion(tableId);
  const publish = usePublishTableVersion(tableId);
  const retire = useRetireTableVersion(tableId);
  const [editingTable, setEditingTable] = useState(false);
  const [editor, setEditor] = useState<{ version?: LookupVersion; copyFrom?: LookupVersion } | null>(null);
  const [publishing, setPublishing] = useState<LookupVersion | null>(null);
  const tb = query.data?.table;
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
        title={tb ? `${tb.code} – ${name(tb)}` : tf('table.title')}
        breadcrumb={[{ label: tf('table.title'), to: '/payroll/lookup-tables' }, { label: tb?.code ?? '…' }]}
        extra={
          tb ? (
            <PermissionGate anyOf={P.FORMULA_UPDATE}>
              <Space>
                <Button icon={<EditOutlined />} onClick={() => setEditingTable(true)}>
                  {t('action.edit')}
                </Button>
                <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditor({})} disabled={tb.status !== 'ACTIVE'}>
                  {tf('version.create')}
                </Button>
              </Space>
            </PermissionGate>
          ) : null
        }
      />
      {query.error ? <ProblemAlert error={query.error} /> : null}
      {tb ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('field.code'), value: <code>{tb.code}</code> },
              { label: t('field.nameVi'), value: tb.nameVi },
              { label: t('field.nameEn'), value: tb.nameEn },
              { label: tf('table.kind'), value: tf(`table.kindName.${tb.kind}`) },
              {
                label: tf('table.usage'),
                value: <code>{tb.kind === 'BANDS' ? `BRACKET("${tb.code}", …)` : `LOOKUP("${tb.code}", ${tb.keyTypes.map((_, i) => `k${i + 1}`).join(', ')})`}</code>,
              },
              { label: t('field.status'), value: <StatusTag status={tb.status} /> },
            ]}
          />
          <DataTable<LookupVersion>
            data={versions}
            isLoading={query.isLoading}
            locale={{ emptyText: tf('version.empty') }}
            expandable={{ expandedRowRender: (v) => <RowsTable table={tb} rows={v.rows} /> }}
            columns={[
              { title: tp('common.versionNo'), dataIndex: 'versionNo', width: 90 },
              { title: tp('common.validity'), key: 'validity', render: (_, v) => <Validity from={v.validFrom} to={v.validTo} /> },
              { title: tf('tableVersion.rowCount'), dataIndex: 'rowCount', align: 'right' },
              { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PayStatusTag status={s} /> },
              { title: tp('usedBy.title'), key: 'usedBy', render: (_, v) => <UsedByRuns runs={v.usedBy} /> },
              { title: tf('version.publishedAt'), dataIndex: 'publishedAt', render: (d?: string | null) => formatDateTime(d) },
              ...(canUpdate
                ? [
                    {
                      title: t('field.actions'),
                      key: 'actions',
                      render: (_: unknown, v: LookupVersion) => (
                        <Space size={4} wrap>
                          {v.status === 'DRAFT' ? (
                            <>
                              <Button size="small" onClick={() => setEditor({ version: v })}>
                                {t('action.edit')}
                              </Button>
                              <Button size="small" type="primary" onClick={() => setPublishing(v)}>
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
                            </>
                          ) : (
                            <Button size="small" onClick={() => setEditor({ copyFrom: v })} disabled={tb.status !== 'ACTIVE'}>
                              {t('action.copy')}
                            </Button>
                          )}
                          {v.status === 'PUBLISHED' && v.usedBy.length === 0 ? (
                            <ConfirmButton
                              size="small"
                              danger
                              title={tf('version.retireConfirm')}
                              onConfirm={() => act(() => retire.mutateAsync({ versionId: v.id, version: v.version }), tf('version.retired'))}
                            >
                              {tf('version.retire')}
                            </ConfirmButton>
                          ) : null}
                        </Space>
                      ),
                    },
                  ]
                : []),
            ]}
          />
          {editingTable ? <LookupTableDrawer table={tb} onClose={() => setEditingTable(false)} /> : null}
          {editor ? <LookupVersionDrawer table={tb} version={editor.version} copyFrom={editor.copyFrom} onClose={() => setEditor(null)} /> : null}
          {publishing ? (
            <PublishModal
              title={tf('version.publishTitle', { code: tb.code, no: publishing.versionNo })}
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
