import { useState } from 'react';
import { Alert, Button, Drawer, Select, Space, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { StatutoryBar, useStatutoryChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { pitApi, RESIDENCIES, type RecalcMonth, type ResidencyCheck, type ResidencyRun } from './api';
import { usePitMutation, useRecalculation, useResidencyChecks } from './queries';
import { money, monthLabel, NotesAlert, PitStatusTag, ResidencyTag } from './components';
import { PIT_NS } from './i18n';

/** The 183-day residency check of a legal entity's employees, with the hand-off of mismatches to People. */
export function ResidencyChecksPage() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const choice = useStatutoryChoice();
  const list = useResidencyChecks(choice.legalEntityId, choice.year);
  const [result, setResult] = useState<ResidencyRun | null>(null);
  const [recalc, setRecalc] = useState<ResidencyCheck | null>(null);
  const run = usePitMutation(() => pitApi.runResidencyChecks(choice.legalEntityId as string, choice.year));
  const send = usePitMutation(pitApi.sendResidencyCheck);
  const dismiss = usePitMutation(pitApi.dismissResidencyCheck);
  const error = run.error ?? send.error ?? dismiss.error;

  return (
    <div>
      <PageHeader
        title={tt('residency.title')}
        subTitle={tt('residency.subTitle')}
        extra={
          <PermissionGate anyOf={P.PIT_UPDATE}>
            <Button type="primary" disabled={!choice.legalEntityId} loading={run.isPending} onClick={() => void run.mutateAsync(undefined).then(setResult, () => undefined)}>
              {tt('residency.run')}
            </Button>
          </PermissionGate>
        }
      >
        <StatutoryBar choice={choice} mode="year" />
      </PageHeader>
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      {result ? (
        <Alert
          type={result.flagged > 0 ? 'warning' : 'success'}
          showIcon
          closable
          onClose={() => setResult(null)}
          style={{ marginBottom: 12 }}
          message={tt('residency.ran', { checked: result.checked, flagged: result.flagged, date: formatDate(result.asOf) })}
        />
      ) : null}
      <DataTable<ResidencyCheck>
        rowKey="id"
        data={list.data ?? []}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tt('residency.empty') }}
        columns={[
          { title: tt('field.employeeNo'), dataIndex: 'employeeNo' },
          { title: tt('field.fullName'), dataIndex: 'fullName' },
          { title: tt('residency.asOf'), dataIndex: 'asOf', render: formatDate },
          { title: tt('residency.daysYear'), dataIndex: 'daysInCalendarYear', align: 'right' },
          {
            title: tt('residency.daysWindow'),
            key: 'window',
            align: 'right',
            render: (_, c) => (c.daysInWindow != null ? `${c.daysInWindow}${c.windowStart ? ` (${tt('residency.from', { date: formatDate(c.windowStart) })})` : ''}` : null),
          },
          {
            title: tt('residency.computed'),
            key: 'computed',
            render: (_, c) => (
              <>
                <ResidencyTag residency={c.computedResidency} />
                {c.computedBasis ? <Tag>{tt(`basis.${c.computedBasis}`, { defaultValue: c.computedBasis })}</Tag> : null}
              </>
            ),
          },
          { title: tt('residency.people'), dataIndex: 'peopleResidency', render: (r?: string | null) => <ResidencyTag residency={r} /> },
          { title: tt('residency.mismatch'), dataIndex: 'mismatch', render: (m: boolean) => (m ? <Tag color="red">{tt('auth.yes')}</Tag> : null) },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PitStatusTag status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, c) => (
              <Space>
                <Button size="small" onClick={() => setRecalc(c)}>
                  {tt('residency.whatIf')}
                </Button>
                {c.status === 'OPEN' ? (
                  <PermissionGate anyOf={P.PIT_UPDATE}>
                    <ConfirmButton size="small" type="primary" title={tt('residency.sendConfirm')} onConfirm={() => send.mutateAsync(c.id).then(() => fb.done(tt('residency.sent')))}>
                      {tt('residency.send')}
                    </ConfirmButton>
                    <ConfirmButton size="small" title={tt('residency.dismissConfirm')} onConfirm={() => dismiss.mutateAsync(c.id).then(() => fb.done(tt('residency.dismissed')))}>
                      {tt('residency.dismiss')}
                    </ConfirmButton>
                  </PermissionGate>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {recalc ? <RecalcDrawer check={recalc} onClose={() => setRecalc(null)} /> : null}
    </div>
  );
}

/** The tax year recalculated under another residency (PIT_VIEW): withheld vs recalculated per month. */
function RecalcDrawer({ check, onClose }: { check: ResidencyCheck; onClose: () => void }) {
  const { t: tt } = useTranslation(PIT_NS);
  const [residency, setResidency] = useState(check.computedResidency);
  const q = useRecalculation({ personId: check.personId, taxYear: check.taxYear, residency });
  const r = q.data;
  return (
    <Drawer open width={980} onClose={onClose} title={tt('residency.whatIfTitle', { name: check.fullName ?? '', year: check.taxYear })}>
      <Space style={{ marginBottom: 12 }}>
        <span>{tt('residency.recalcAs')}</span>
        <Select aria-label={tt('field.residency')} value={residency} onChange={setResidency} style={{ width: 200 }} options={RESIDENCIES.map((x) => ({ value: x, label: tt(`residency.${x}`) }))} />
      </Space>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {r ? (
        <>
          <NotesAlert notes={r.notes} />
          <DescriptionList
            size="small"
            column={3}
            style={{ marginBottom: 12 }}
            items={[
              { label: tt('field.pitWithheld'), value: money(r.withheld) },
              { label: tt('residency.recalculated'), value: money(r.recalculated) },
              { label: tt('finalisation.difference'), value: money(r.difference) },
            ]}
          />
          <DataTable<RecalcMonth>
            rowKey={(m) => `${m.taxMonth}-${m.employmentId}`}
            data={r.months}
            pagination={false}
            size="small"
            columns={[
              { title: tt('field.month'), dataIndex: 'taxMonth', render: monthLabel },
              { title: tt('field.residency'), dataIndex: 'residency', render: (x: string) => <ResidencyTag residency={x} /> },
              { title: tt('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
              { title: tt('field.insurance'), dataIndex: 'insurance', align: 'right', render: money },
              { title: tt('field.pitWithheld'), dataIndex: 'withheld', align: 'right', render: money },
              { title: tt('residency.recalculated'), dataIndex: 'recalculated', align: 'right', render: money },
              { title: tt('finalisation.difference'), dataIndex: 'difference', align: 'right', render: money },
            ]}
          />
        </>
      ) : null}
    </Drawer>
  );
}
