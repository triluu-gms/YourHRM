import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, InputNumber, Modal, Popconfirm, Radio, Result, Select, Skeleton, Space } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DescriptionList, MoneyInput, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { DECLINE_REASONS, OFFER_RESPONSES, selectionApi, type Finding, type OfferDraft, type OfferResponse, type OfferView } from './api';
import { FindingsList, findingsOf, NS, StatusTag } from './components';
import { useOffer, useOfferActions } from './queries';
import { PortalLinkButton } from '../public/PortalLinkButton';

interface DraftForm {
  startDate: Dayjs;
  salaryBasis: 'GROSS' | 'NET';
  baseSalaryAmount: number;
  agreedNetAmount?: number;
  probationDays?: number;
  probationPct?: number;
  contractTermMonths?: number;
  outOfBandJustification?: string;
  expiresOn?: Dayjs;
  postProbationContractTypeCode?: 'DEFINITE' | 'INDEFINITE';
  postProbationTermMonths?: number;
}

export function draftFrom(v: DraftForm): OfferDraft {
  return {
    startDate: v.startDate.format('YYYY-MM-DD'),
    salaryBasis: v.salaryBasis,
    baseSalaryAmount: v.baseSalaryAmount,
    agreedNetAmount: v.salaryBasis === 'NET' ? (v.agreedNetAmount ?? null) : null,
    probationDays: v.probationDays ?? null,
    probationPct: v.probationPct ?? null,
    contractTermMonths: v.contractTermMonths ?? null,
    outOfBandJustification: v.outOfBandJustification || null,
    expiresOn: v.expiresOn ? v.expiresOn.format('YYYY-MM-DD') : null,
    postProbationContractTypeCode: v.postProbationContractTypeCode ?? null,
    postProbationTermMonths:
      v.postProbationContractTypeCode === 'DEFINITE' ? (v.postProbationTermMonths ?? null) : null,
  };
}

export function formFrom(o: OfferView): DraftForm {
  return {
    startDate: dayjs(o.startDate),
    salaryBasis: o.salaryBasis,
    baseSalaryAmount: o.baseSalaryAmount ?? 0,
    agreedNetAmount: o.agreedNetAmount ?? undefined,
    probationDays: o.probationDays ?? undefined,
    probationPct: o.probationPct ?? undefined,
    contractTermMonths: o.contractTermMonths ?? undefined,
    outOfBandJustification: o.outOfBandJustification ?? undefined,
    expiresOn: o.expiresOn ? dayjs(o.expiresOn) : undefined,
    postProbationContractTypeCode: o.postProbationContractTypeCode ?? undefined,
    postProbationTermMonths: o.postProbationTermMonths ?? undefined,
  };
}

/** The terms of a draft offer (BR-REC-040): checks run on every save and come back as findings. */
export function OfferDraftForm({ form, initial }: { form: ReturnType<typeof Form.useForm<DraftForm>>[0]; initial?: DraftForm }) {
  const { t } = useTranslation(NS);
  const basis = Form.useWatch('salaryBasis', form);
  const probationDays = Form.useWatch('probationDays', form);
  const postType = Form.useWatch('postProbationContractTypeCode', form);
  return (
    <Form form={form} layout="vertical" initialValues={initial ?? { salaryBasis: 'GROSS' }}>
      <Form.Item name="startDate" label={t('field.startDate')} rules={[{ required: true }]}>
        <DatePicker format="DD/MM/YYYY" />
      </Form.Item>
      <Form.Item name="salaryBasis" label={t('field.salaryBasis')}>
        <Radio.Group options={['GROSS', 'NET']} />
      </Form.Item>
      <Form.Item name="baseSalaryAmount" label={t('field.baseSalary')} rules={[{ required: true }]}>
        <MoneyInput />
      </Form.Item>
      {basis === 'NET' ? (
        <Form.Item name="agreedNetAmount" label={t('field.agreedNet')} rules={[{ required: true }]}>
          <MoneyInput />
        </Form.Item>
      ) : null}
      <Space wrap>
        <Form.Item name="probationDays" label={t('field.probationDays')}>
          <InputNumber min={0} />
        </Form.Item>
        <Form.Item name="probationPct" label={t('field.probationPct')}>
          <InputNumber min={0} max={100} />
        </Form.Item>
        <Form.Item name="contractTermMonths" label={t('field.contractTermMonths')}>
          <InputNumber min={1} />
        </Form.Item>
      </Space>
      {probationDays ? (
        // PPL-P2C-20: the labour contract promised after the probation (optional)
        <Space wrap>
          <Form.Item name="postProbationContractTypeCode" label={t('field.postProbationContractType')}>
            <Select
              allowClear
              style={{ width: 200 }}
              options={['DEFINITE', 'INDEFINITE'].map((v) => ({ value: v, label: t(`contractType.${v}`) }))}
            />
          </Form.Item>
          {postType === 'DEFINITE' ? (
            <Form.Item
              name="postProbationTermMonths"
              label={t('field.postProbationTermMonths')}
              rules={[{ required: true }, { type: 'number', min: 1, max: 36 }]}
            >
              <InputNumber min={1} max={36} />
            </Form.Item>
          ) : null}
        </Space>
      ) : null}
      <Form.Item name="outOfBandJustification" label={t('field.justification')}>
        <Input.TextArea rows={2} />
      </Form.Item>
      <Form.Item name="expiresOn" label={t('field.expiresOn')}>
        <DatePicker format="DD/MM/YYYY" />
      </Form.Item>
    </Form>
  );
}

type Dialog = 'edit' | 'respond' | 'renege' | null;

/**
 * One offer version (BR-REC-040..047): terms (amounts masked without `rec.offer_compensation.view`), check findings,
 * simulation stamp, and the actions of its state: edit / simulate / submit (DRAFT), letter / send (APPROVED),
 * candidate response (SENT), renege (ACCEPTED), withdraw.
 */
export function OfferDetailPage({ offerId }: { offerId: UUID }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const q = useOffer(offerId);
  const actions = useOfferActions(offerId);
  const canManage = usePermission(P.OFFER_MANAGE);
  const [dialog, setDialog] = useState<Dialog>(null);
  const [findings, setFindings] = useState<Finding[] | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [editForm] = Form.useForm<DraftForm>();
  const [respondForm] = Form.useForm<{ response: OfferResponse; declineReasonCode?: string; comment?: string }>();
  const [renegeForm] = Form.useForm<{ reasonCode: string }>();

  const o = q.data;
  if (q.isLoading) return <Skeleton active />;
  if (q.error || !o) {
    return <Result status="404" title={t('offer.notFound')} extra={q.error ? <ProblemAlert error={q.error} /> : null} />;
  }
  const shown = findings ?? o.findings;

  const act = async (a: 'simulate' | 'submit' | 'letter' | 'send' | 'withdraw') => {
    setError(null);
    try {
      const out = await actions.action.mutateAsync(a);
      setFindings(out.findings);
      fb.done(t('offer.done'));
    } catch (e) {
      const f = findingsOf(e);
      if (f.length > 0) setFindings(f);
      setError(e);
    }
  };
  const onEdit = async () => {
    const v = await editForm.validateFields().catch(() => null);
    if (!v) return;
    try {
      const out = await actions.update.mutateAsync(draftFrom(v));
      setFindings(out.findings);
      setDialog(null);
      fb.saved();
    } catch (e) {
      fb.failed(e);
    }
  };
  const onRespond = async () => {
    const v = await respondForm.validateFields().catch(() => null);
    if (!v) return;
    try {
      await actions.respond.mutateAsync({ response: v.response, declineReasonCode: v.response === 'DECLINE' ? (v.declineReasonCode ?? null) : null, comment: v.comment ?? null });
      setDialog(null);
      fb.done(t('offer.done'));
    } catch (e) {
      fb.failed(e);
    }
  };
  const onRenege = async () => {
    const v = await renegeForm.validateFields().catch(() => null);
    if (!v) return;
    try {
      await actions.renege.mutateAsync(v.reasonCode);
      setDialog(null);
      fb.done(t('offer.done'));
    } catch (e) {
      fb.failed(e);
    }
  };
  const money = (v: number | null) => (o.amountsVisible ? formatMoney(v, o.currencyCode) : t('common.hidden'));
  const draft = o.status === 'DRAFT';

  return (
    <>
      <PageHeader
        title={t('offer.title', { version: o.offerVersion })}
        subTitle={<StatusTag status={o.status} />}
        extra={
          canManage ? (
            <Space wrap>
              {draft ? (
                <>
                  <Button
                    onClick={() => {
                      editForm.setFieldsValue(formFrom(o));
                      setDialog('edit');
                    }}
                  >
                    {t('offer.edit')}
                  </Button>
                  <Button onClick={() => act('simulate')}>{t('offer.simulate')}</Button>
                  <Button type="primary" onClick={() => act('submit')}>
                    {t('offer.submit')}
                  </Button>
                </>
              ) : null}
              {o.status === 'APPROVED' ? (
                <>
                  <Button onClick={() => act('letter')}>{t('offer.letter')}</Button>
                  <Button type="primary" disabled={!o.offerLetterDocumentId} onClick={() => act('send')}>
                    {t('offer.send')}
                  </Button>
                </>
              ) : null}
              {o.status === 'ACCEPTED' ? <Button onClick={() => setDialog('renege')}>{t('offer.renege')}</Button> : null}
              {['DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'SENT'].includes(o.status) ? (
                <Popconfirm title={t('offer.withdrawConfirm')} onConfirm={() => act('withdraw')}>
                  <Button danger>{t('offer.withdraw')}</Button>
                </Popconfirm>
              ) : null}
            </Space>
          ) : null
        }
      />
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        {error ? <ProblemAlert error={error} /> : null}
        {!o.amountsVisible ? <Alert type="info" showIcon message={t('offer.amountsHidden')} /> : null}
        <DescriptionList
          items={[
            { label: t('field.startDate'), value: formatDate(o.startDate) },
            { label: t('field.contractType'), value: o.contractTypeCode },
            { label: t('field.contractTermMonths'), value: o.contractTermMonths, hideEmpty: true },
            { label: t('field.salaryBasis'), value: o.salaryBasis },
            { label: t('field.baseSalary'), value: money(o.baseSalaryAmount) },
            { label: t('field.agreedNet'), value: o.salaryBasis === 'NET' ? money(o.agreedNetAmount) : null, hideEmpty: true },
            { label: t('field.probationDays'), value: o.probationDays },
            {
              label: t('field.postProbationContractType'),
              value: o.postProbationContractTypeCode
                ? `${t(`contractType.${o.postProbationContractTypeCode}`)}${o.postProbationTermMonths ? ` (${o.postProbationTermMonths})` : ''}`
                : null,
              hideEmpty: true,
            },
            { label: t('field.probationPct'), value: o.probationPct },
            { label: t('field.compaRatio'), value: o.compaRatio },
            { label: t('field.outOfBand'), value: o.outOfBand ? t('common.yes') : t('common.no') },
            { label: t('field.justification'), value: o.outOfBandJustification, hideEmpty: true },
            { label: t('field.minorAtStart'), value: o.minorAtStart ? t('common.yes') : null, hideEmpty: true },
            { label: t('field.expiresOn'), value: formatDate(o.expiresOn) },
            { label: t('field.grossEstimate'), value: o.grossEstimate !== null ? money(o.grossEstimate) : null, hideEmpty: true },
            { label: t('field.netEstimate'), value: o.netEstimate !== null ? money(o.netEstimate) : null, hideEmpty: true },
            {
              label: t('field.simulation'),
              value: o.simulatedAt ? `${o.simLegalPackId} / ${o.simOverrideVersion} (${formatDateTime(o.simulatedAt)})` : null,
            },
            { label: t('field.letter'), value: o.offerLetterDocumentId ? t('common.yes') : t('common.none') },
            {
              label: t('field.response'),
              value: o.respondedAt
                ? `${formatDateTime(o.respondedAt)}${o.responseChannel ? ` (${t(`responseChannel.${o.responseChannel}`)})` : ''}`
                : null,
              hideEmpty: true,
            },
            { label: t('field.renegedAt'), value: o.renegedAt ? formatDateTime(o.renegedAt) : null, hideEmpty: true },
          ]}
        />
        {o.simEngineVersion === 'rec-stub-0' ? <Alert type="warning" showIcon message={t('offer.simulationStub')} /> : null}
        {o.simulatedAt ? <Alert type="info" showIcon message={t('offer.estimateExcludesAllowances')} data-testid="estimate-scope" /> : null}
        <Card size="small" title={t('offer.findings')}>
          <FindingsList findings={shown} />
        </Card>
        <PermissionGate anyOf={[P.OFFER_RESPOND]}>
          {o.status === 'SENT' ? <Button onClick={() => setDialog('respond')}>{t('offer.respond')}</Button> : null}
        </PermissionGate>
        <PermissionGate anyOf={[P.OFFER_MANAGE]}>
          {o.status === 'SENT' ? <PortalLinkButton issue={() => selectionApi.offerPortalLink(o.id)} /> : null}
        </PermissionGate>
        <Link to="/recruitment/applications/$applicationId/selection" params={{ applicationId: o.applicationId }}>
          {t('app.title')}
        </Link>
      </Space>
      <Modal open={dialog === 'edit'} title={t('offer.edit')} onOk={onEdit} onCancel={() => setDialog(null)} destroyOnHidden>
        <OfferDraftForm form={editForm} />
      </Modal>
      <Modal open={dialog === 'respond'} title={t('offer.respond')} onOk={onRespond} onCancel={() => setDialog(null)}>
        <Form form={respondForm} layout="vertical">
          <Form.Item name="response" label={t('offer.response')} rules={[{ required: true }]}>
            <Select options={OFFER_RESPONSES.map((r) => ({ value: r, label: t(`offer.responses.${r}`) }))} />
          </Form.Item>
          <Form.Item noStyle dependencies={['response', 'declineReasonCode']}>
            {({ getFieldValue }) => {
              const declining = getFieldValue('response') === 'DECLINE';
              const other = declining && getFieldValue('declineReasonCode') === 'OTHER';
              return (
                <>
                  {declining ? (
                    <Form.Item name="declineReasonCode" label={t('field.reason')} rules={[{ required: true }]}>
                      <Select options={DECLINE_REASONS.map((r) => ({ value: r, label: t(`offer.declineReasons.${r}`) }))} />
                    </Form.Item>
                  ) : null}
                  <Form.Item
                    name="comment"
                    label={t('field.comment')}
                    extra={other ? t('offer.otherNoteRequired') : undefined}
                    rules={other ? [{ required: true, whitespace: true, message: t('offer.otherNoteRequired') }, { max: 500 }] : []}
                  >
                    <Input.TextArea rows={2} maxLength={other ? 500 : 2000} />
                  </Form.Item>
                </>
              );
            }}
          </Form.Item>
        </Form>
      </Modal>
      <Modal open={dialog === 'renege'} title={t('offer.renege')} onOk={onRenege} onCancel={() => setDialog(null)}>
        <Form form={renegeForm} layout="vertical">
          <Form.Item name="reasonCode" label={t('field.reason')} rules={[{ required: true }]}>
            <Input />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}
