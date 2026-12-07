import { useState } from 'react';
import { Alert, Button, Drawer, Space, Tabs, Tag, Typography } from 'antd';
import { DownloadOutlined, ImportOutlined, PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, DescriptionList, PageHeader, ProblemAlert } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { StatutoryBar, useStatutoryChoice, type StatutoryChoice } from '../../common';
import { C12_IMPORT_TYPE, type C12Difference, type DeclarationLine, type SiDeclaration } from './api';
import { useC12, useDownloadSiDeclaration, useSiDeclaration, useSiDeclarations } from './queries';
import { C12ResultTag, DeclarationStatusTag, money, monthLabel } from './components';
import { GenerateModal } from './forms';
import { INSURANCE_NS } from './i18n';

/** VSS declarations D02-LT / TK1-TS of a legal entity's month and the C12-TS reconciliation (BR-PAY-047). */
export function SiDeclarationsPage() {
  const { t: ti } = useTranslation(INSURANCE_NS);
  const choice = useStatutoryChoice();
  const [tab, setTab] = useState('declarations');

  return (
    <div>
      <PageHeader title={ti('declarations.title')} subTitle={ti('declarations.subTitle')}>
        <StatutoryBar choice={choice} mode="month" />
      </PageHeader>
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          { key: 'declarations', label: ti('declarations.tab'), children: <DeclarationsTab choice={choice} /> },
          { key: 'c12', label: ti('c12.tab'), children: <C12Tab choice={choice} active={tab === 'c12'} /> },
        ]}
      />
    </div>
  );
}

function DeclarationsTab({ choice }: { choice: StatutoryChoice }) {
  const { t } = useTranslation();
  const { t: ti } = useTranslation(INSURANCE_NS);
  const list = useSiDeclarations(choice.legalEntityId, choice.monthIso);
  const download = useDownloadSiDeclaration();
  const [generating, setGenerating] = useState(false);
  const [viewing, setViewing] = useState<UUID | null>(null);

  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Button type="primary" icon={<PlusOutlined />} disabled={!choice.legalEntityId} onClick={() => setGenerating(true)}>
          {ti('declarations.generate')}
        </Button>
      </Space>
      {download.error ? <ProblemAlert error={download.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<SiDeclaration>
        rowKey="id"
        data={list.data ?? []}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: ti('declarations.empty') }}
        columns={[
          { title: ti('field.form'), dataIndex: 'formCode', render: (f: string) => ti(`form.${f}`, { defaultValue: f }) },
          { title: ti('field.seqNo'), dataIndex: 'seqNo', align: 'right' },
          { title: ti('field.unit'), dataIndex: 'siUnitCode', render: (c?: string | null) => (c ? <code>{c}</code> : null) },
          { title: ti('field.lineCount'), dataIndex: 'lineCount', align: 'right' },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <DeclarationStatusTag status={s} /> },
          { title: ti('field.exportedAt'), dataIndex: 'exportedAt', render: (d?: string | null) => (d ? formatDateTime(d) : null) },
          {
            title: '',
            key: 'actions',
            render: (_, d) => (
              <Space>
                <Button size="small" onClick={() => setViewing(d.id)}>
                  {ti('declarations.view')}
                </Button>
                <Button
                  size="small"
                  icon={<DownloadOutlined />}
                  disabled={d.status === 'CANCELLED' || d.status === 'DRAFT'}
                  loading={download.isPending && download.variables?.id === d.id}
                  onClick={() => download.mutate(d)}
                >
                  {ti('declarations.download')}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      {generating && choice.legalEntityId ? (
        <GenerateModal legalEntityId={choice.legalEntityId} month={choice.monthIso} onClose={() => setGenerating(false)} />
      ) : null}
      {viewing ? <DeclarationDrawer id={viewing} onClose={() => setViewing(null)} /> : null}
    </>
  );
}

function DeclarationDrawer({ id, onClose }: { id: UUID; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: ti } = useTranslation(INSURANCE_NS);
  const q = useSiDeclaration(id);
  const d = q.data;
  return (
    <Drawer open width={1000} onClose={onClose} title={d ? `${ti(`form.${d.formCode}`, { defaultValue: d.formCode })} · ${monthLabel(d.month)} · #${d.seqNo}` : ''}>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {d ? (
        <>
          <DescriptionList
            size="small"
            column={3}
            items={[
              { label: ti('field.unit'), value: d.siUnitCode },
              { label: ti('field.formVersion'), value: d.formVersion },
              { label: t('field.status'), value: <DeclarationStatusTag status={d.status} /> },
            ]}
          />
          {d.notes.length > 0 ? (
            <Alert type="warning" showIcon style={{ margin: '12px 0' }} message={<ul style={{ margin: 0, paddingLeft: 16 }}>{d.notes.map((n) => <li key={n}>{n}</li>)}</ul>} />
          ) : null}
          <DataTable<DeclarationLine>
            rowKey="lineNo"
            data={d.lines}
            locale={{ emptyText: ti('declarations.noLines') }}
            columns={[
              { title: '#', dataIndex: 'lineNo', width: 50 },
              { title: ti('field.employeeNo'), dataIndex: 'employeeNo' },
              { title: ti('field.fullName'), dataIndex: 'fullName' },
              {
                title: ti('field.change'),
                dataIndex: 'changeType',
                render: (c: string, l) => {
                  const change = ti(`changeType.${c}`, { defaultValue: c });
                  const reason = l.reasonCode ? ti(`change.${l.reasonCode}`, { defaultValue: l.reasonCode }) : null;
                  return reason && reason !== change ? `${change} (${reason})` : change;
                },
              },
              { title: ti('field.plan'), dataIndex: 'planCode', render: (c?: string | null) => (c ? <code>{c}</code> : null) },
              { title: ti('field.fromMonth'), dataIndex: 'fromMonth', render: monthLabel },
              { title: ti('field.toMonth'), dataIndex: 'toMonth', render: monthLabel },
              { title: ti('field.oldBasis'), dataIndex: 'oldBasis', align: 'right', render: money },
              { title: ti('field.newBasis'), dataIndex: 'newBasis', align: 'right', render: money },
              { title: ti('field.types'), dataIndex: 'insuranceTypes', render: (ts: string[]) => siTypesText(ts, (x) => ti(`siType.${x}`, { defaultValue: x })) },
            ]}
          />
        </>
      ) : null}
    </Drawer>
  );
}

function C12Tab({ choice, active }: { choice: StatutoryChoice; active: boolean }) {
  const { t: ti } = useTranslation(INSURANCE_NS);
  const q = useC12(choice.legalEntityId, choice.monthIso, active);
  const r = q.data;
  const columns = (withEmployee: boolean) => [
    { title: ti('c12.fund'), dataIndex: 'fund', render: (f: string) => ti(`siType.${f}`, { defaultValue: f }) },
    ...(withEmployee ? [{ title: ti('field.employeeNo'), dataIndex: 'employeeNo' }] : []),
    { title: ti('c12.payroll'), dataIndex: 'payroll', align: 'right' as const, render: money },
    { title: ti('c12.notice'), dataIndex: 'notice', align: 'right' as const, render: money },
    { title: ti('c12.difference'), dataIndex: 'difference', align: 'right' as const, render: money },
    { title: ti('c12.resultTitle'), dataIndex: 'result', render: (x: string) => <C12ResultTag result={x} /> },
  ];
  return (
    <>
      <Space style={{ marginBottom: 12 }} wrap>
        <Link to="/core/imports" title={C12_IMPORT_TYPE}>
          <Button icon={<ImportOutlined />}>{ti('c12.import')}</Button>
        </Link>
        {r ? <Tag color={r.source === 'LEDGER' ? 'green' : 'gold'}>{ti(`c12.source.${r.source}`, { defaultValue: r.source })}</Tag> : null}
        {r?.reconciledAt ? <Typography.Text type="secondary">{ti('c12.reconciledAt', { at: formatDateTime(r.reconciledAt) })}</Typography.Text> : null}
      </Space>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {r && r.notes.length > 0 ? (
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message={<ul style={{ margin: 0, paddingLeft: 16 }}>{r.notes.map((n) => <li key={n}>{n}</li>)}</ul>} />
      ) : null}
      <Typography.Title level={5}>{ti('c12.funds')}</Typography.Title>
      <DataTable<C12Difference> rowKey="fund" data={r?.funds ?? []} isLoading={q.isLoading} columns={columns(false)} />
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        {ti('c12.employees')}
      </Typography.Title>
      <DataTable<C12Difference>
        rowKey={(x) => `${x.fund}-${x.employeeNo ?? ''}`}
        data={r?.employees ?? []}
        isLoading={q.isLoading}
        locale={{ emptyText: ti('c12.noEmployees') }}
        columns={columns(true)}
      />
    </>
  );
}

/** D02-LT insurance types in the statutory order (BHXH, BHYT, BHTN, TNLĐ-BNN), comma separated. */
const SI_TYPE_ORDER = ['SI', 'HI', 'UI', 'OA_OD'];
function siTypesText(types: string[] | null | undefined, label: (type: string) => string): string {
  const rank = (x: string) => (SI_TYPE_ORDER.indexOf(x) < 0 ? SI_TYPE_ORDER.length : SI_TYPE_ORDER.indexOf(x));
  return [...(types ?? [])].sort((a, b) => rank(a) - rank(b)).map(label).join(', ');
}
