import { useState } from 'react';
import { Button, Descriptions, Select, Space } from 'antd';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { StatutoryBar, useStatutoryChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { statutory2Api as api, type SiRetroAdjustment } from './api';
import { useS2Mutation, useSiRetro, useSiRetroSummary } from './queries';
import { money, monthLabel, ReasonModal, S2Tag } from './components';
import { S2_NS } from './i18n';

const STATUSES = ['DETECTED', 'CONFIRMED', 'DECLARED', 'DISMISSED'];

/** Retroactive SI adjustments of a legal entity's declaration month, with late-payment interest (BR-PAY-048). */
export function SiRetroPage() {
  const { t } = useTranslation(S2_NS);
  const fb = useFeedback();
  const choice = useStatutoryChoice();
  const [status, setStatus] = useState<string | undefined>();
  const list = useSiRetro(choice.legalEntityId, choice.monthIso, status);
  const summary = useSiRetroSummary(choice.legalEntityId, choice.monthIso);
  const detect = useS2Mutation(api.siRetroDetect);
  const confirm = useS2Mutation(api.siRetroConfirm);
  const dismiss = useS2Mutation(api.siRetroDismiss);
  const [dismissing, setDismissing] = useState<SiRetroAdjustment | null>(null);
  const s = summary.data;

  return (
    <div>
      <PageHeader
        title={t('siRetro.title')}
        subTitle={t('siRetro.subTitle')}
        extra={
          <PermissionGate anyOf={P.SI_RETRO}>
            <Button
              type="primary"
              disabled={!choice.legalEntityId}
              loading={detect.isPending}
              onClick={() =>
                detect
                  .mutateAsync({ legalEntityId: choice.legalEntityId as string, declarationMonth: choice.monthIso })
                  .then((r) => fb.done(t('siRetro.detected', { count: r.detected })))
                  .catch(fb.failed)
              }
            >
              {t('siRetro.detect')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <StatutoryBar choice={choice} mode="month" />
          <Select allowClear aria-label={t('field.status')} placeholder={t('field.status')} style={{ width: 180 }} value={status} onChange={setStatus}
            options={STATUSES.map((v) => ({ value: v, label: t(`status.${v}`) }))} />
        </Space>
      </PageHeader>
      {s ? (
        <Descriptions size="small" column={4} style={{ marginBottom: 12 }}>
          <Descriptions.Item label={t('siRetro.count')}>{s.adjustments}</Descriptions.Item>
          <Descriptions.Item label={t('field.eeDelta')}>{money(s.eeDelta)}</Descriptions.Item>
          <Descriptions.Item label={t('field.erDelta')}>{money(s.erDelta)}</Descriptions.Item>
          <Descriptions.Item label={t('field.interest')}>{money(s.interest)}</Descriptions.Item>
        </Descriptions>
      ) : null}
      {confirm.error ? <ProblemAlert error={confirm.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<SiRetroAdjustment>
        rowKey="id"
        data={list.data ?? []}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('siRetro.empty') }}
        columns={[
          { title: t('field.employee'), key: 'emp', render: (_, a) => `${a.employeeNo ?? ''} ${a.fullName ?? ''}`.trim() },
          { title: t('field.originMonth'), dataIndex: 'originMonth', render: monthLabel },
          { title: t('field.insuranceType'), dataIndex: 'insuranceType' },
          { title: t('field.cause'), dataIndex: 'cause', render: (c: string) => t(`cause.${c}`, { defaultValue: c }) },
          { title: t('field.oldBasis'), dataIndex: 'oldBasis', align: 'right', render: money },
          { title: t('field.newBasis'), dataIndex: 'newBasis', align: 'right', render: money },
          { title: t('field.eeDelta'), dataIndex: 'eeDelta', align: 'right', render: money },
          { title: t('field.erDelta'), dataIndex: 'erDelta', align: 'right', render: money },
          { title: t('field.lateDays'), dataIndex: 'lateDays', align: 'right' },
          { title: t('field.interest'), dataIndex: 'interestAmount', align: 'right', render: money },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <S2Tag status={v} /> },
          {
            title: '',
            key: 'actions',
            render: (_, a) =>
              a.status === 'DETECTED' ? (
                <PermissionGate anyOf={P.SI_RETRO}>
                  <Space>
                    <ConfirmButton size="small" title={t('siRetro.confirmQ')}
                      onConfirm={() => confirm.mutateAsync({ id: a.id, declarationMonth: choice.monthIso, version: a.version }).then(() => fb.done())}>
                      {t('siRetro.confirm')}
                    </ConfirmButton>
                    <Button size="small" danger onClick={() => setDismissing(a)}>{t('siRetro.dismiss')}</Button>
                  </Space>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      <ReasonModal
        title={t('siRetro.dismiss')}
        open={!!dismissing}
        error={dismiss.error}
        submitting={dismiss.isPending}
        onClose={() => setDismissing(null)}
        onSubmit={(reason) =>
          dismissing && dismiss.mutateAsync({ id: dismissing.id, reason, version: dismissing.version }).then(() => setDismissing(null))
        }
      />
    </div>
  );
}
