import { useState } from 'react';
import { Alert, Button, Card, Checkbox, Modal, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { AsOfPicker, ConfirmButton, DataTable, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, today } from '@/shared/format';
import { EmployeeSelect, LegalEntityName, LegalEntitySelect, PAY_NS, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { Assignment, BatchResult, Unassigned } from './api';
import { useApplyRules, useAssignments, useCancelAssignment, useUnassigned } from './queries';
import { AssignDrawer } from './forms';
import { GROUPS_NS } from './i18n';

/**
 * Pay-group assignment (BR-PAY-085, IF-PAY-P-19): employees without a pay group on a date, applying the rules to a
 * legal entity, manual overrides, and the assignment history of one employee.
 */
export function AssignmentsPage() {
  const { t } = useTranslation();
  const { t: tg } = useTranslation(GROUPS_NS);
  const fb = useFeedback();
  const canAssign = usePermission(P.PAYGROUP_ASSIGN);
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [asOf, setAsOf] = useState(today());
  const [assigning, setAssigning] = useState<{ employmentId?: UUID; legalEntityId?: UUID } | null>(null);
  const [result, setResult] = useState<BatchResult | null>(null);
  const unassigned = useUnassigned(legalEntityId, asOf);
  const apply = useApplyRules();

  const runRules = async () => {
    if (!legalEntityId) return;
    try {
      setResult(await apply.mutateAsync({ legalEntityId, asOf }));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={tg('assign.pageTitle')}
        subTitle={tg('assign.subTitle')}
        extra={
          <PermissionGate anyOf={P.PAYGROUP_ASSIGN}>
            <Space>
              <ConfirmButton disabled={!legalEntityId} loading={apply.isPending} title={tg('assign.applyConfirm')} onConfirm={runRules}>
                {tg('assign.apply')}
              </ConfirmButton>
              <Button type="primary" onClick={() => setAssigning({ legalEntityId })}>
                {tg('assign.title')}
              </Button>
            </Space>
          </PermissionGate>
        }
      >
        <Space wrap>
          <LegalEntitySelect aria-label={t('field.legalEntity')} placeholder={t('field.legalEntity')} style={{ width: 280 }} value={legalEntityId} onChange={setLegalEntityId} />
          <AsOfPicker value={asOf} onChange={setAsOf} />
        </Space>
      </PageHeader>

      <Typography.Title level={5}>{tg('assign.unassignedTitle')}</Typography.Title>
      <DataTable<Unassigned>
        rowKey="employmentId"
        data={unassigned.data}
        isLoading={unassigned.isLoading}
        error={unassigned.error}
        locale={{ emptyText: tg('assign.unassignedEmpty') }}
        columns={[
          { title: tg('field.employeeNo'), dataIndex: 'employeeNo' },
          { title: tg('field.fullName'), dataIndex: 'fullName' },
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id: UUID) => <LegalEntityName id={id} /> },
          { title: tg('field.hireDate'), dataIndex: 'hireDate', render: (d?: string | null) => formatDate(d) },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} /> },
          ...(canAssign
            ? [
                {
                  title: t('field.actions'),
                  key: 'actions',
                  render: (_: unknown, r: Unassigned) => (
                    <Button size="small" onClick={() => setAssigning({ employmentId: r.employmentId, legalEntityId: r.legalEntityId })}>
                      {tg('assign.title')}
                    </Button>
                  ),
                },
              ]
            : []),
        ]}
      />

      <EmployeeHistory />

      {assigning ? <AssignDrawer employmentId={assigning.employmentId} legalEntityId={assigning.legalEntityId} onClose={() => setAssigning(null)} /> : null}
      <Modal open={!!result} title={tg('assign.resultTitle')} onCancel={() => setResult(null)} footer={<Button onClick={() => setResult(null)}>{t('action.close')}</Button>}>
        {result ? <BatchSummary result={result} /> : null}
      </Modal>
    </div>
  );
}

function BatchSummary({ result }: { result: BatchResult }) {
  const { t: tg } = useTranslation(GROUPS_NS);
  const counts = result.assigned.reduce<Record<string, number>>((acc, e) => ({ ...acc, [e.outcome]: (acc[e.outcome] ?? 0) + 1 }), {});
  return (
    <div>
      <Typography.Paragraph>{tg('assign.resultAsOf', { date: formatDate(result.asOf) })}</Typography.Paragraph>
      <Space wrap style={{ marginBottom: 12 }}>
        {Object.entries(counts).map(([k, n]) => (
          <Tag key={k} color={k === 'ASSIGNED' ? 'green' : k === 'NO_MATCHING_RULE' ? 'orange' : 'default'}>
            {tg(`outcome.${k}`, { defaultValue: k })}: {n}
          </Tag>
        ))}
      </Space>
      {result.unmatched.length > 0 ? (
        <Alert
          type="warning"
          showIcon
          message={tg('assign.unmatched', { count: result.unmatched.length })}
          description={result.unmatched
            .slice(0, 20)
            .map((u) => `${u.employeeNo} – ${u.fullName}`)
            .join(', ')}
        />
      ) : null}
    </div>
  );
}

function EmployeeHistory() {
  const { t } = useTranslation();
  const { t: tg } = useTranslation(GROUPS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const canAssign = usePermission(P.PAYGROUP_ASSIGN);
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [withCancelled, setWithCancelled] = useState(false);
  const history = useAssignments(employmentId, withCancelled);
  const cancel = useCancelAssignment();

  return (
    <Card size="small" title={tg('assign.historyTitle')} style={{ marginTop: 24 }}>
      <Space wrap style={{ marginBottom: 12 }}>
        <EmployeeSelect aria-label={tg('field.employee')} style={{ width: 320 }} value={employmentId} onChange={setEmploymentId} />
        <Checkbox checked={withCancelled} onChange={(e) => setWithCancelled(e.target.checked)}>
          {tg('assign.withCancelled')}
        </Checkbox>
      </Space>
      {employmentId ? (
        <DataTable<Assignment>
          data={history.data}
          isLoading={history.isLoading}
          error={history.error}
          locale={{ emptyText: tg('assign.historyEmpty') }}
          columns={[
            { title: tg('field.payGroup'), dataIndex: 'payGroupCode', render: (c: string) => <code>{c}</code> },
            { title: tp('common.validity'), key: 'validity', render: (_, a) => <Validity from={a.validFrom} to={a.validTo} /> },
            { title: tg('field.source'), dataIndex: 'source', render: (s: string) => tg(`source.${s}`, { defaultValue: s }) },
            { title: tg('field.reasonCode'), dataIndex: 'reasonCode' },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} /> },
            ...(canAssign
              ? [
                  {
                    title: t('field.actions'),
                    key: 'actions',
                    render: (_: unknown, a: Assignment) =>
                      a.status === 'ACTIVE' && a.source === 'MANUAL' ? (
                        <ConfirmButton
                          size="small"
                          danger
                          title={tg('assign.cancelConfirm')}
                          onConfirm={async () => {
                            try {
                              await cancel.mutateAsync(a.id);
                              fb.done(tg('assign.cancelled'));
                            } catch (e) {
                              fb.failed(e);
                            }
                          }}
                        >
                          {t('action.cancel')}
                        </ConfirmButton>
                      ) : null,
                  },
                ]
              : []),
          ]}
        />
      ) : null}
    </Card>
  );
}
