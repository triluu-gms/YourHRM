import { useState } from 'react';
import { Alert, Button, Space, Tabs, Tag } from 'antd';
import { EditOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { AsOfPicker, DataTable, PageHeader } from '@/shared/components';
import { today } from '@/shared/format';
import { LegalEntityName, LegalEntitySelect, PayComponentSelect, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { GlMapping, Journal, UnmappedComponent } from './api';
import { useGlMappings, useUnmapped } from './queries';
import { MappingDrawer, PreviewForm } from './forms';
import { ComponentName, JournalLines, UnmappedAlert } from './components';
import { GL_NS } from './i18n';

/** GL mappings (US-PAY-101, BR-PAY-113): the mappings in force, the components still unmapped, a journal preview. */
export function GlMappingsPage() {
  const { t } = useTranslation(GL_NS);
  const [editing, setEditing] = useState<{ mapping?: GlMapping } | null>(null);
  return (
    <div>
      <PageHeader
        title={t('mappings.title')}
        subTitle={t('mappings.subTitle')}
        extra={
          <PermissionGate anyOf={P.GL_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing({})}>
              {t('mapping.create')}
            </Button>
          </PermissionGate>
        }
      />
      <Tabs
        destroyInactiveTabPane
        items={[
          { key: 'mappings', label: t('tab.mappings'), children: <MappingsTab onEdit={(m) => setEditing({ mapping: m })} /> },
          { key: 'unmapped', label: t('tab.unmapped'), children: <UnmappedTab /> },
          { key: 'preview', label: t('tab.preview'), children: <PreviewTab /> },
        ]}
      />
      {editing ? <MappingDrawer mapping={editing.mapping} onClose={() => setEditing(null)} /> : null}
    </div>
  );
}

function MappingsTab({ onEdit }: { onEdit: (m: GlMapping) => void }) {
  const { t } = useTranslation(GL_NS);
  const canUpdate = usePermission(P.GL_UPDATE);
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [componentCode, setComponentCode] = useState<string | undefined>();
  const [asOf, setAsOf] = useState(today());
  const q = useGlMappings({ legalEntityId, componentCode, asOf });
  const rows = [...(q.data ?? [])].sort((a, b) => a.componentCode.localeCompare(b.componentCode) || b.validFrom.localeCompare(a.validFrom));
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <LegalEntitySelect aria-label={t('field.legalEntity')} placeholder={t('field.legalEntity')} style={{ width: 280 }} value={legalEntityId} onChange={setLegalEntityId} />
        <PayComponentSelect valueKind="code" allowClear aria-label={t('field.component')} placeholder={t('field.component')} style={{ width: 280 }} value={componentCode} onChange={setComponentCode} />
        <AsOfPicker value={asOf} onChange={setAsOf} />
      </Space>
      <DataTable<GlMapping>
        data={rows}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('mappings.empty') }}
        columns={[
          { title: t('field.component'), dataIndex: 'componentCode', render: (c: string) => <ComponentName code={c} /> },
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id?: UUID | null) => (id ? <LegalEntityName id={id} /> : <Tag>{t('mapping.allEntities')}</Tag>) },
          { title: t('field.costCategory'), dataIndex: 'costCategory', render: (c: string) => t(`costCategory.${c}`, { defaultValue: c }) },
          { title: t('field.debitAccount'), dataIndex: 'debitAccount', render: (a: string) => <code>{a}</code> },
          { title: t('field.creditAccount'), dataIndex: 'creditAccount', render: (a: string) => <code>{a}</code> },
          { title: t('field.chart'), dataIndex: 'chartOfAccounts' },
          { title: t('field.validity'), key: 'validity', render: (_, m) => <Validity from={m.validFrom} to={m.validTo} /> },
          {
            title: '',
            key: 'edit',
            align: 'right',
            render: (_, m) =>
              canUpdate ? (
                <Button size="small" icon={<EditOutlined />} aria-label={t('mapping.edit')} onClick={() => onEdit(m)}>
                  {t('mapping.edit')}
                </Button>
              ) : null,
          },
        ]}
      />
    </>
  );
}

function UnmappedTab() {
  const { t } = useTranslation(GL_NS);
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [asOf, setAsOf] = useState(today());
  const q = useUnmapped(legalEntityId, asOf);
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <LegalEntitySelect aria-label={t('field.legalEntity')} placeholder={t('field.legalEntity')} style={{ width: 280 }} value={legalEntityId} onChange={setLegalEntityId} />
        <AsOfPicker value={asOf} onChange={setAsOf} />
      </Space>
      {!legalEntityId ? (
        <Alert type="info" showIcon message={t('unmapped.pickEntity')} />
      ) : (
        <DataTable<UnmappedComponent>
          rowKey="componentCode"
          data={q.data}
          isLoading={q.isLoading}
          error={q.error}
          locale={{ emptyText: t('unmapped.none') }}
          columns={[
            { title: t('field.component'), dataIndex: 'componentCode', render: (c: string) => <ComponentName code={c} /> },
            { title: t('field.componentType'), dataIndex: 'componentType', render: (k: string) => t(`kind.${k}`, { defaultValue: k }) },
            { title: t('field.system'), dataIndex: 'system', render: (s: boolean) => (s ? <Tag>{t('unmapped.system')}</Tag> : null) },
          ]}
        />
      )}
    </>
  );
}

function PreviewTab() {
  const [journal, setJournal] = useState<Journal | null>(null);
  return (
    <>
      <PreviewForm onResult={setJournal} />
      {journal ? (
        <div style={{ marginTop: 16 }}>
          <UnmappedAlert items={journal.unmapped} />
          <JournalLines lines={journal.lines} totalDebit={journal.totalDebit} totalCredit={journal.totalCredit} />
        </div>
      ) : null}
    </>
  );
}
