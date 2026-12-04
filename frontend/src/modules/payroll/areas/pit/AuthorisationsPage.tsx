import { useState } from 'react';
import { Alert, Button, Select, Space, Tag, Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { StatutoryBar, useStatutoryChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { AUTH_STATUSES, pitApi, type Authorisation, type Evaluation } from './api';
import { useAuthorisations, usePitMutation } from './queries';
import { PitStatusTag } from './components';
import { DecisionModal, OverrideModal } from './forms';
import { PIT_NS } from './i18n';

/** Who authorises the employer to finalise their PIT for a year (BR-PAY 05/QTT): evaluate, record, withdraw, override. */
export function AuthorisationsPage() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const choice = useStatutoryChoice({ year: new Date().getFullYear() - 1 });
  const [status, setStatus] = useState<string | undefined>();
  const list = useAuthorisations(choice.legalEntityId, choice.year, status);
  const [evaluation, setEvaluation] = useState<Evaluation | null>(null);
  const evaluate = usePitMutation(() => pitApi.evaluateAuthorisations(choice.legalEntityId as string, choice.year));
  const withdraw = usePitMutation(pitApi.withdrawAuthorisation);
  const [recording, setRecording] = useState(false);
  const [overriding, setOverriding] = useState<Authorisation | null>(null);

  return (
    <div>
      <PageHeader
        title={tt('auth.title')}
        subTitle={tt('auth.subTitle')}
        extra={
          <PermissionGate anyOf={P.PIT_UPDATE}>
            <Space>
              <Button
                disabled={!choice.legalEntityId}
                loading={evaluate.isPending}
                onClick={() => void evaluate.mutateAsync(undefined).then(setEvaluation, () => undefined)}
              >
                {tt('auth.evaluate')}
              </Button>
              <Button type="primary" disabled={!choice.legalEntityId} onClick={() => setRecording(true)}>
                {tt('auth.record')}
              </Button>
            </Space>
          </PermissionGate>
        }
      >
        <Space wrap>
          <StatutoryBar choice={choice} mode="year" />
          <Select
            aria-label={t('field.status')}
            placeholder={t('field.status')}
            allowClear
            style={{ width: 200 }}
            value={status}
            onChange={setStatus}
            options={AUTH_STATUSES.map((s) => ({ value: s, label: tt(`status.${s}`) }))}
          />
        </Space>
      </PageHeader>
      {evaluate.error ? <ProblemAlert error={evaluate.error} style={{ marginBottom: 12 }} /> : null}
      {withdraw.error ? <ProblemAlert error={withdraw.error} style={{ marginBottom: 12 }} /> : null}
      {evaluation ? (
        <Alert
          type={evaluation.frozen ? 'warning' : 'success'}
          showIcon
          closable
          onClose={() => setEvaluation(null)}
          style={{ marginBottom: 12 }}
          message={tt('auth.evaluated', { evaluated: evaluation.evaluated, eligible: evaluation.eligible, notEligible: evaluation.notEligible })}
          description={evaluation.frozen ? tt('auth.frozen') : undefined}
        />
      ) : null}
      <DataTable<Authorisation>
        rowKey="id"
        data={list.data ?? []}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tt('auth.empty') }}
        columns={[
          { title: tt('field.employeeNo'), dataIndex: 'employeeNo' },
          { title: tt('field.fullName'), dataIndex: 'fullName' },
          {
            title: tt('auth.eligible'),
            key: 'eligible',
            render: (_, a) =>
              a.eligible ? (
                <Tag color="green">{tt('auth.yes')}</Tag>
              ) : (
                <Tooltip title={a.reasons.map((r) => tt(`reason.${r}`, { defaultValue: r })).join('; ')}>
                  <Tag color="red">{tt('auth.no')}</Tag>
                </Tooltip>
              ),
          },
          { title: tt('auth.otherIncome'), dataIndex: 'otherIncomeDeclaration', render: (x?: string | null) => (x ? tt(`otherIncome.${x}`, { defaultValue: x }) : null) },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PitStatusTag status={s} /> },
          {
            title: tt('auth.signed'),
            key: 'signed',
            render: (_, a) => (a.signedAt ? `${formatDateTime(a.signedAt)}${a.signedVia ? ` · ${tt(`via.${a.signedVia}`, { defaultValue: a.signedVia })}` : ''}` : null),
          },
          { title: tt('auth.override'), key: 'override', render: (_, a) => (a.override ? <Tooltip title={a.overrideNote}><Tag color="purple">{tt('auth.overridden')}</Tag></Tooltip> : null) },
          {
            title: '',
            key: 'actions',
            render: (_, a) => (
              <PermissionGate anyOf={P.PIT_UPDATE}>
                <Space>
                  {a.status === 'AUTHORISED' ? (
                    <ConfirmButton size="small" title={tt('auth.withdrawConfirm')} onConfirm={() => withdraw.mutateAsync(a.id).then(() => fb.done(tt('auth.withdrawn')))}>
                      {tt('auth.withdraw')}
                    </ConfirmButton>
                  ) : null}
                  <Button size="small" onClick={() => setOverriding(a)}>
                    {tt('auth.overrideButton')}
                  </Button>
                </Space>
              </PermissionGate>
            ),
          },
        ]}
      />
      {recording && choice.legalEntityId ? <DecisionModal legalEntityId={choice.legalEntityId} taxYear={choice.year} onClose={() => setRecording(false)} /> : null}
      {overriding ? <OverrideModal auth={overriding} onClose={() => setOverriding(null)} /> : null}
    </div>
  );
}
