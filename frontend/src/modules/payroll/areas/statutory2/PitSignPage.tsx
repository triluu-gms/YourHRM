import { useState } from 'react';
import { Alert, Button, Descriptions, Drawer, Popconfirm, Space, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { StatutoryBar, useStatutoryChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { Certificate } from '../pit/api';
import { statutory2Api as api, type PitSignature, type PitTransmission, type SignBatchResult, type SignOverviewRow } from './api';
import { useS2Mutation, useSignCertificates, useSignOverview, useSignState } from './queries';
import { S2Tag } from './components';
import { S2_NS } from './i18n';

type Row = Certificate & { sign?: SignOverviewRow };

/**
 * What can be sent for a certificate: ISSUE once signed, CANCEL once cancelled or replaced after an accepted ISSUE (a
 * replacement's ISSUE sends the replaced certificate's CANCEL first, PAY-P2-22).
 */
function canTransmit(c: Row): boolean {
  const s = c.sign;
  if (c.status === 'ISSUED') return c.signatureStatus === 'SIGNED' && (!s?.transmissionKind || s.transmissionStatus === 'REJECTED');
  if (c.status === 'CANCELLED' || c.status === 'REPLACED') return s?.transmissionKind === 'ISSUE' && s.transmissionStatus === 'ACCEPTED';
  return false;
}

/**
 * Digital signature of PIT withholding certificates and their transmission to the tax authority (BR-PAY-059 P2). The
 * certificates are issued, cancelled and replaced on the certificates screen (Phase 1); here they are signed and sent.
 */
export function PitSignPage() {
  const { t } = useTranslation(S2_NS);
  const fb = useFeedback();
  const choice = useStatutoryChoice();
  // PAY-P2-23: listed with pay.pit.view (the signer does not need pay.pit.declaration, which issues them)
  const certificates = useSignCertificates(choice.legalEntityId, choice.year);
  const overview = useSignOverview(choice.legalEntityId);
  const sign = useS2Mutation(api.sign);
  const transmit = useS2Mutation(api.transmit);
  const batch = useS2Mutation(api.signBatch);
  const [batchResult, setBatchResult] = useState<SignBatchResult | null>(null);
  const [open, setOpen] = useState<UUID | null>(null);
  const [notes, setNotes] = useState<string[]>([]);
  const [sodRule, setSodRule] = useState<string | null>(null);
  const byId = new Map((overview.data?.rows ?? []).map((r) => [r.certificateId, r]));
  const rows: Row[] = (certificates.data ?? []).map((c) => ({ ...c, sign: byId.get(c.id) }));
  const error = sign.error ?? transmit.error ?? batch.error;
  const count = (k: string) => batchResult?.counts[k] ?? 0;
  const batchErrors = (batchResult?.items ?? []).filter((i) => i.outcome === 'ERROR');

  return (
    <div>
      <PageHeader title={t('sign.title')} subTitle={t('sign.subTitle')}>
        <StatutoryBar choice={choice} mode="year" />
        <PermissionGate anyOf={P.PIT_SIGN}>
          <Popconfirm
            title={t('sign.batchConfirm')}
            disabled={!choice.legalEntityId}
            onConfirm={() =>
              choice.legalEntityId
                ? batch
                    .mutateAsync({ legalEntityId: choice.legalEntityId, taxYear: choice.year, actions: ['refresh', 'sign', 'transmit'] })
                    .then(setBatchResult)
                : undefined
            }>
            <Button type="primary" disabled={!choice.legalEntityId} loading={batch.isPending} data-testid="pit-sign-batch">
              {t('sign.batch')}
            </Button>
          </Popconfirm>
        </PermissionGate>
      </PageHeader>
      {batchResult ? (
        <Alert
          type={batchErrors.length > 0 ? 'warning' : 'success'}
          showIcon
          closable
          onClose={() => setBatchResult(null)}
          style={{ marginBottom: 12 }}
          message={t('sign.batchResult', {
            certificates: batchResult.certificates,
            signed: count('sign.done'),
            sent: count('transmit.done'),
            refreshed: count('refresh.done'),
            failed: count('sign.failed') + count('transmit.failed') + count('refresh.failed'),
          })}
          description={
            <>
              {batchResult.remaining > 0 ? <div>{t('sign.batchRemaining', { remaining: batchResult.remaining })}</div> : null}
              {batchErrors.length > 0 ? (
                <div>
                  {t('sign.batchErrors')}: {batchErrors.map((i) => `${i.number} (${i.action}: ${i.error ?? ''})`).join('; ')}
                </div>
              ) : null}
            </>
          }
        />
      ) : null}
      {overview.data && !overview.data.signerAvailable ? (
        <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('sign.signerUnavailable')} />
      ) : null}
      {overview.data && !overview.data.gatewayAvailable ? (
        <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('sign.gatewayUnavailable')} />
      ) : null}
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      {sodRule ? (
        <Alert
          type="warning"
          showIcon
          closable
          onClose={() => setSodRule(null)}
          style={{ marginBottom: 12 }}
          message={t('sign.sodTitle')}
          description={t('sign.sodWarning', { rule: sodRule })}
        />
      ) : null}
      {notes.length > 0 ? (
        <Alert
          type={notes.some((n) => n.startsWith('replacement-not-sent')) ? 'warning' : 'info'}
          showIcon
          closable
          onClose={() => setNotes([])}
          style={{ marginBottom: 12 }}
          message={notes.some((n) => n.startsWith('replacement-not-sent')) ? t('sign.replacementHeld') : t('sign.replacedCancelSent')}
          description={notes.join('; ')}
        />
      ) : null}
      <DataTable<Row>
        rowKey="id"
        data={rows}
        isLoading={certificates.isLoading}
        error={certificates.error}
        locale={{ emptyText: t('sign.empty') }}
        columns={[
          { title: t('field.number'), key: 'no', render: (_, c) => `${c.symbol} ${c.number}` },
          { title: t('field.recipient'), key: 'who', render: (_, c) => `${c.employeeNo ?? ''} ${c.recipientName ?? ''}`.trim() },
          { title: t('field.certificateStatus'), dataIndex: 'status', render: (v: string) => <S2Tag status={v} /> },
          { title: t('field.signature'), key: 'sig', render: (_, c) => <S2Tag status={c.sign?.signStatus === 'PENDING' || c.sign?.signStatus === 'FAILED' ? c.sign.signStatus : c.signatureStatus} /> },
          {
            title: t('field.transmission'),
            key: 'tx',
            render: (_, c) => (c.sign?.transmissionKind ? <Space size={4}>{t(`kind.${c.sign.transmissionKind}`)}<S2Tag status={c.sign.transmissionStatus} /></Space> : null),
          },
          {
            title: '',
            key: 'actions',
            render: (_, c) => (
              <Space>
                <PermissionGate anyOf={P.PIT_SIGN}>
                  {c.status === 'ISSUED' && c.signatureStatus !== 'SIGNED' && c.sign?.signStatus !== 'PENDING' ? (
                    <Button size="small" type="primary" loading={sign.isPending && sign.variables === c.id}
                      onClick={() =>
                        sign.mutateAsync(c.id).then((r) => {
                          setSodRule(r.signatures[0]?.sodWarning ?? null);
                          fb.done(t(`sign.result.${r.signatures[0]?.status ?? 'FAILED'}`));
                        })
                      }>
                      {t('sign.sign')}
                    </Button>
                  ) : null}
                  {canTransmit(c) ? (
                    <Button size="small" loading={transmit.isPending && transmit.variables === c.id}
                      onClick={() =>
                        transmit.mutateAsync(c.id).then((r) => {
                          setNotes(r.notes ?? []);
                          fb.done(t('sign.sent'));
                        })
                      }>
                      {t('sign.transmit')}
                    </Button>
                  ) : null}
                </PermissionGate>
                <Button size="small" type="link" onClick={() => setOpen(c.id)}>{t('sign.details')}</Button>
              </Space>
            ),
          },
        ]}
      />
      {open ? <SignDrawer id={open} onClose={() => setOpen(null)} /> : null}
    </div>
  );
}

function SignDrawer({ id, onClose }: { id: UUID; onClose: () => void }) {
  const { t } = useTranslation(S2_NS);
  const state = useSignState(id);
  const refreshSign = useS2Mutation(api.refreshSign);
  const cancelSign = useS2Mutation(api.cancelSign);
  const refreshTx = useS2Mutation(api.refreshTransmission);
  const s = state.data;
  const error = refreshSign.error ?? cancelSign.error ?? refreshTx.error;
  return (
    <Drawer open onClose={onClose} width={760} title={s ? `${t('sign.details')} · ${s.number}` : t('sign.details')} destroyOnHidden>
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      {s ? (
        <>
          <Descriptions size="small" column={2} style={{ marginBottom: 12 }}>
            <Descriptions.Item label={t('field.certificateStatus')}><S2Tag status={s.certificateStatus} /></Descriptions.Item>
            <Descriptions.Item label={t('field.signature')}><S2Tag status={s.signatureStatus} /></Descriptions.Item>
          </Descriptions>
          <Typography.Title level={5}>{t('sign.signatures')}</Typography.Title>
          <DataTable<PitSignature>
            rowKey="id"
            data={s.signatures}
            columns={[
              { title: t('field.createdAt'), dataIndex: 'createdAt', render: (d: string) => formatDateTime(d) },
              { title: t('field.status'), dataIndex: 'status', render: (v: string) => <S2Tag status={v} /> },
              { title: t('field.signer'), dataIndex: 'signerSubject' },
              { title: t('field.message'), dataIndex: 'message' },
              {
                title: '',
                key: 'a',
                render: (_, g) =>
                  g.status === 'PENDING' ? (
                    <PermissionGate anyOf={P.PIT_SIGN}>
                      <Space>
                        <Button size="small" onClick={() => void refreshSign.mutateAsync(g.id)}>{t('sign.refresh')}</Button>
                        <Button size="small" danger onClick={() => void cancelSign.mutateAsync(g.id)}>{t('action.cancel')}</Button>
                      </Space>
                    </PermissionGate>
                  ) : null,
              },
            ]}
          />
          <Typography.Title level={5} style={{ marginTop: 16 }}>{t('sign.transmissions')}</Typography.Title>
          <DataTable<PitTransmission>
            rowKey="id"
            data={s.transmissions}
            columns={[
              { title: t('field.sentAt'), dataIndex: 'sentAt', render: (d: string) => formatDateTime(d) },
              { title: t('field.kind'), dataIndex: 'kind', render: (k: string) => t(`kind.${k}`, { defaultValue: k }) },
              { title: t('field.status'), dataIndex: 'status', render: (v: string) => <S2Tag status={v} /> },
              { title: t('field.reference'), dataIndex: 'reference' },
              { title: t('field.message'), dataIndex: 'message' },
              {
                title: '',
                key: 'a',
                render: (_, x) =>
                  x.status === 'SENT' ? (
                    <PermissionGate anyOf={P.PIT_SIGN}>
                      <Button size="small" onClick={() => void refreshTx.mutateAsync(x.id)}>{t('sign.refresh')}</Button>
                    </PermissionGate>
                  ) : null,
              },
            ]}
          />
        </>
      ) : null}
    </Drawer>
  );
}
