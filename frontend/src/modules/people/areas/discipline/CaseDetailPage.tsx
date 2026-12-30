import { useState } from 'react';
import { Alert, Button, Card, Checkbox, DatePicker, Form, Input, InputNumber, Result, Select, Skeleton, Space, Steps, Upload } from 'antd';
import { UploadOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, DescriptionList, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate } from '@/shared/format';
import { fromIsoDate, toIsoDate } from '../../common';
import { DocumentLink } from '../compliance/evidence';
import { PeoplePermissions as P } from '../../permissions';
import { ATTENDEE_ROLES, SANCTIONS, type Attendee, type Sanction } from './api';
import { DisciplineStatusTag, ReasonDrawer, SignatoryFields } from './components';
import { DISCIPLINE_NS } from './i18n';
import { LiabilitiesTable, LiabilityDrawer } from './LiabilityPages';
import { useCase, useCaseActions, useLiabilities } from './queries';
import { WorkSuspensionsCard } from './WorkSuspensions';
import { useLiveSeparation } from '../separation/queries';
import { StartSeparationDrawer } from '../separation/StartSeparationDrawer';

/** Max months of an extended raise period (Labour Code art. 124); the legal parameter is checked by the backend. */
const MAX_EXTEND_RAISE_MONTHS = 6;

const STEP: Record<string, number> = { OPEN: 0, HEARING: 1, PENDING_APPROVAL: 2, DECIDED: 3, EXPUNGED: 4, CLOSED: 4 };

interface HearingForm {
  hearingDate: Dayjs;
  hearingLocation?: string;
  invitationSentOn?: Dayjs;
  unionRepresentativeNote?: string;
  attendees: Attendee[];
}

interface ProposalForm {
  sanctionCode: Sanction;
  sanctionMonths?: number;
  decisionDate?: Dayjs;
  sanctionFrom?: Dayjs;
  extend: boolean;
  limitationExtendedTo?: Dayjs;
  forbiddenPeriodEnd?: Dayjs;
  limitationExtensionReason?: string;
  signatoryName?: string;
  signatoryTitle?: string;
}

/**
 * One discipline case, step by step (BR-PPL-080..084): the violation and its limitation, the hearing (employee and
 * union representative invited), the sanction proposal sent to approval, the decision, the expungement; the work
 * suspensions and material liabilities linked to the case.
 */
export function CaseDetailPage({ caseId }: { caseId: UUID }) {
  const { t } = useTranslation(DISCIPLINE_NS);
  const fb = useFeedback();
  const q = useCase(caseId);
  const actions = useCaseActions(caseId);
  const canLiability = usePermission(P.LIABILITY_VIEW);
  const liabilities = useLiabilities(canLiability ? q.data?.employmentId : undefined);
  const [drawer, setDrawer] = useState<'hearing' | 'proposal' | 'cancel' | 'expunge' | 'close' | 'liability' | 'separation' | null>(null);
  // PPL-P2C-18: after a dismissal, offer the separation pre-filled, unless the employment already has a live one
  const canSeparate = usePermission(P.SEPARATION_CREATE);
  const dismissed = q.data?.status === 'CLOSED' && q.data?.sanctionCode === 'DISMISSAL';
  const liveSeparation = useLiveSeparation(q.data?.employmentId ?? '', canSeparate && dismissed);
  const [hearingForm] = Form.useForm<HearingForm>();
  const [proposalForm] = Form.useForm<ProposalForm>();
  const sanction = Form.useWatch('sanctionCode', proposalForm);
  const extend = Form.useWatch('extend', proposalForm);
  const attendees = Form.useWatch('attendees', hearingForm);

  const c = q.data;
  if (q.isLoading) return <Skeleton active />;
  if (q.error || !c) {
    return <Result status="404" title={t('detail.notFound')} extra={q.error ? <ProblemAlert error={q.error} /> : null} />;
  }

  const limitEnd = c.limitationExtendedTo ?? c.limitationDeadline;
  const daysLeft = limitEnd ? dayjs(limitEnd).diff(dayjs().startOf('day'), 'day') : null;
  const active = ['OPEN', 'HEARING'].includes(c.status);
  const offerSeparation = canSeparate && dismissed && liveSeparation.isSuccess && liveSeparation.data === null;
  const canEarlyExpunge = c.status === 'DECIDED' && c.sanctionCode === 'EXTEND_RAISE';
  const unionInvited = (attendees ?? []).some((a) => a?.role === 'UNION_REP');

  const saveHearing = async () => {
    const v = await hearingForm.validateFields();
    try {
      await actions.hearing.mutateAsync({
        hearingDate: toIsoDate(v.hearingDate)!,
        hearingLocation: v.hearingLocation?.trim() || null,
        invitationSentOn: toIsoDate(v.invitationSentOn),
        unionRepresentativeNote: v.unionRepresentativeNote?.trim() || null,
        attendees: (v.attendees ?? []).map((a) => ({
          role: a.role,
          fullName: a.fullName?.trim() ?? '',
          employmentId: a.employmentId ?? null,
          attended: a.attended ?? null,
          note: a.note?.trim() || null,
        })),
        version: c.version,
      });
      fb.saved();
      setDrawer(null);
    } catch {
      /* shown in the drawer */
    }
  };
  const savePropose = async () => {
    const v = await proposalForm.validateFields();
    try {
      await actions.propose.mutateAsync({
        sanctionCode: v.sanctionCode,
        sanctionMonths: v.sanctionCode === 'EXTEND_RAISE' ? (v.sanctionMonths ?? null) : null,
        decisionDate: toIsoDate(v.decisionDate),
        sanctionFrom: toIsoDate(v.sanctionFrom),
        forbiddenPeriodEnd: v.extend ? toIsoDate(v.forbiddenPeriodEnd) : null,
        limitationExtendedTo: v.extend ? toIsoDate(v.limitationExtendedTo) : null,
        limitationExtensionReason: v.extend ? v.limitationExtensionReason?.trim() || null : null,
        signatoryName: v.signatoryName || null,
        signatoryTitle: v.signatoryTitle || null,
        version: c.version,
      });
      fb.done(t('submitted'));
      setDrawer(null);
    } catch {
      /* shown in the drawer */
    }
  };
  const reasonAction = async (kind: 'cancel' | 'expunge' | 'close', reason: string) => {
    try {
      await actions[kind].mutateAsync({ reason, version: c.version });
      fb.saved();
      setDrawer(null);
    } catch {
      /* shown in the drawer */
    }
  };

  const uploadMinutes = async (file: File) => {
    try {
      await actions.minutes.mutateAsync({ file, version: c.version });
      fb.saved();
    } catch (e) {
      fb.failed(e);
    }
  };
  const canUploadMinutes = ['HEARING', 'PENDING_APPROVAL', 'DECIDED'].includes(c.status);

  const hearingInitial: Partial<HearingForm> = {
    hearingDate: fromIsoDate(c.hearingDate) ?? undefined,
    hearingLocation: c.hearingLocation ?? undefined,
    invitationSentOn: fromIsoDate(c.invitationSentOn) ?? undefined,
    unionRepresentativeNote: c.unionRepresentativeNote ?? undefined,
    attendees: c.attendees?.length
      ? c.attendees
      : [
          { role: 'EMPLOYEE', fullName: c.employeeName, employmentId: c.employmentId },
          { role: 'UNION_REP', fullName: '' },
        ],
  };

  return (
    <div>
      <PageHeader
        title={
          <Space wrap>
            {t('detail.title', { name: `${c.employeeNo} · ${c.employeeName}` })}
            <DisciplineStatusTag status={c.status} />
          </Space>
        }
        breadcrumb={[{ label: t('title'), to: '/people/discipline' }, { label: formatDate(c.violationDate) }]}
        extra={
          <>
            <Link to="/people/employees/$employmentId" params={{ employmentId: c.employmentId }}>
              <Button>{t('openEmployee')}</Button>
            </Link>
            {offerSeparation ? (
              <Button type="primary" onClick={() => setDrawer('separation')}>
                {t('detail.openSeparation')}
              </Button>
            ) : null}
            <PermissionGate anyOf={P.DISCIPLINE_UPDATE}>
              {active ? (
                <Button type={c.status === 'OPEN' ? 'primary' : 'default'} onClick={() => setDrawer('hearing')}>
                  {t('detail.recordHearing')}
                </Button>
              ) : null}
              {c.status === 'HEARING' ? (
                <Button type="primary" onClick={() => setDrawer('proposal')}>
                  {t('detail.propose')}
                </Button>
              ) : null}
              {canEarlyExpunge ? <Button onClick={() => setDrawer('expunge')}>{t('detail.expungeEarly')}</Button> : null}
              {active ? <Button onClick={() => setDrawer('close')}>{t('detail.close')}</Button> : null}
              {active ? (
                <Button danger onClick={() => setDrawer('cancel')}>
                  {t('detail.cancel')}
                </Button>
              ) : null}
            </PermissionGate>
          </>
        }
      />

      <Card size="small" style={{ marginBottom: 16 }}>
        <Steps
          size="small"
          current={STEP[c.status] ?? 0}
          status={c.status === 'CANCELLED' ? 'error' : c.status === 'EXPUNGED' || c.status === 'CLOSED' ? 'finish' : 'process'}
          items={(['OPEN', 'HEARING', 'PENDING_APPROVAL', 'DECIDED', 'EXPUNGED'] as const).map((s) => ({ title: t(`step.${s}`) }))}
        />
      </Card>

      {active && daysLeft !== null ? (
        <Alert
          type={daysLeft < 0 ? 'error' : daysLeft <= 30 ? 'warning' : 'info'}
          showIcon
          style={{ marginBottom: 16 }}
          message={daysLeft < 0 ? t('detail.limitationPassed', { date: formatDate(limitEnd) }) : t('detail.limitationLeft', { count: daysLeft, date: formatDate(limitEnd) })}
        />
      ) : null}
      {c.status === 'CANCELLED' ? (
        <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={t('detail.cancelledWith', { reason: c.cancelReason ?? '' })} />
      ) : null}
      {c.status === 'CLOSED' ? (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          message={c.closeReason ? t('detail.closedWith', { date: formatDate(c.closedOn), reason: c.closeReason }) : t('detail.closedDismissal', { date: formatDate(c.closedOn) })}
        />
      ) : null}
      {c.status === 'PENDING_APPROVAL' ? <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('detail.pendingHint')} /> : null}

      <Space direction="vertical" size="large" style={{ width: '100%' }}>
        <Card size="small" title={t('detail.violation')}>
          <DescriptionList
            items={[
              { label: t('field.violationDate'), value: formatDate(c.violationDate) },
              { label: t('field.discoveredDate'), value: formatDate(c.discoveredDate) },
              { label: t('field.category'), value: t(`category.${c.violationCategory}`) },
              { label: t('field.rule'), value: c.ruleReference },
              { label: t('field.limitation'), value: formatDate(c.limitationDeadline) },
              { label: t('field.limitationExtendedTo'), value: formatDate(c.limitationExtendedTo), hideEmpty: true },
              { label: t('field.limitationExtensionReason'), value: c.limitationExtensionReason, hideEmpty: true },
              { label: t('field.description'), value: c.description, span: 3 },
              { label: t('field.evidence'), value: c.evidenceNote, span: 3 },
            ]}
          />
        </Card>

        <Card size="small" title={t('detail.hearing')}>
          {c.hearingDate ? (
            <>
              <DescriptionList
                items={[
                  { label: t('field.hearingDate'), value: formatDate(c.hearingDate) },
                  { label: t('field.hearingLocation'), value: c.hearingLocation },
                  { label: t('field.invitationSentOn'), value: formatDate(c.invitationSentOn) },
                  { label: t('field.unionNote'), value: c.unionRepresentativeNote, hideEmpty: true, span: 3 },
                  {
                    label: t('field.minutes'),
                    value: (
                      <Space size="small" wrap>
                        {c.hearingMinutesDocumentId ? <DocumentLink documentId={c.hearingMinutesDocumentId} /> : <span>{t('detail.noMinutes')}</span>}
                        {canUploadMinutes ? (
                          <PermissionGate anyOf={P.DISCIPLINE_UPDATE}>
                            <Upload
                              accept=".pdf,.jpg,.jpeg,.png"
                              showUploadList={false}
                              beforeUpload={(f) => {
                                void uploadMinutes(f);
                                return false;
                              }}
                            >
                              <Button size="small" icon={<UploadOutlined />} loading={actions.minutes.isPending}>
                                {c.hearingMinutesDocumentId ? t('detail.replaceMinutes') : t('detail.uploadMinutes')}
                              </Button>
                            </Upload>
                          </PermissionGate>
                        ) : null}
                      </Space>
                    ),
                    span: 3,
                  },
                ]}
              />
              <DataTable<Attendee>
                rowKey={(a) => `${a.role}-${a.fullName}`}
                style={{ marginTop: 12 }}
                data={c.attendees ?? []}
                columns={[
                  { title: t('field.attendeeRole'), dataIndex: 'role', render: (v: string) => t(`role.${v}`, { defaultValue: v }) },
                  { title: t('field.fullName'), dataIndex: 'fullName' },
                  { title: t('field.attended'), dataIndex: 'attended', render: (v?: boolean | null) => (v == null ? '' : v ? t('yes') : t('no')) },
                  { title: t('field.note'), dataIndex: 'note' },
                ]}
              />
            </>
          ) : (
            <span>{t('detail.noHearing')}</span>
          )}
        </Card>

        <Card size="small" title={t('detail.decision')}>
          <DescriptionList
            items={[
              { label: t('field.sanction'), value: c.sanctionCode ? t(`sanction.${c.sanctionCode}`) : null },
              { label: t('field.sanctionMonths'), value: c.sanctionMonths, hideEmpty: true },
              { label: t('field.decisionDate'), value: formatDate(c.decisionDate) },
              {
                label: t('field.decisionNo'),
                value: c.decisionId ? (
                  <Link to="/people/decisions/$decisionId" params={{ decisionId: c.decisionId }}>
                    {c.decisionNo ?? t('open')}
                  </Link>
                ) : (
                  c.decisionNo
                ),
              },
              { label: t('field.sanctionPeriod'), value: c.sanctionFrom ? `${formatDate(c.sanctionFrom)} – ${formatDate(c.sanctionTo) || '…'}` : null },
              { label: t('field.expungeDate'), value: formatDate(c.expungeDate) },
              { label: t('field.expungedOn'), value: formatDate(c.expungedOn), hideEmpty: true },
              { label: t('field.expungeKind'), value: c.expungeKind ? t(`expungeKind.${c.expungeKind}`, { defaultValue: c.expungeKind }) : null, hideEmpty: true },
              { label: t('field.expungeNote'), value: c.expungeNote, hideEmpty: true },
            ]}
          />
        </Card>

        <WorkSuspensionsCard employmentId={c.employmentId} caseId={c.id} defaultReason={c.description} />

        <PermissionGate anyOf={P.LIABILITY_VIEW}>
          <Card
            size="small"
            title={t('liability.title')}
            extra={
              <PermissionGate anyOf={P.LIABILITY_UPDATE}>
                <Button size="small" onClick={() => setDrawer('liability')}>
                  {t('liability.new')}
                </Button>
              </PermissionGate>
            }
          >
            <LiabilitiesTable
              rows={(liabilities.data ?? []).filter((l) => l.disciplineCaseId === c.id)}
              isLoading={liabilities.isLoading}
              error={liabilities.error}
            />
          </Card>
        </PermissionGate>
      </Space>

      <FormDrawer
        open={drawer === 'hearing'}
        onClose={() => setDrawer(null)}
        title={t('detail.recordHearing')}
        width={720}
        onSubmit={() => void saveHearing()}
        submitting={actions.hearing.isPending}
        error={actions.hearing.error}
      >
        <Form form={hearingForm} layout="vertical" initialValues={hearingInitial}>
          <Space size="middle" wrap>
            <Form.Item name="hearingDate" label={t('field.hearingDate')} rules={[{ required: true }]}>
              <DatePicker format={DATE_FORMAT} disabledDate={(d) => d.isBefore(dayjs(c.violationDate), 'day')} />
            </Form.Item>
            <Form.Item name="invitationSentOn" label={t('field.invitationSentOn')}>
              <DatePicker format={DATE_FORMAT} />
            </Form.Item>
          </Space>
          <Form.Item name="hearingLocation" label={t('field.hearingLocation')}>
            <Input />
          </Form.Item>
          <Form.List
            name="attendees"
            rules={[
              {
                validator: (_, list?: Attendee[]) =>
                  (list ?? []).some((a) => a?.role === 'EMPLOYEE') ? Promise.resolve() : Promise.reject(new Error(t('errors.employee-must-be-invited'))),
              },
            ]}
          >
            {(fields, { add, remove }, { errors }) => (
              <Card size="small" title={t('field.attendees')} style={{ marginBottom: 16 }}>
                {fields.map((f) => (
                  <Space key={f.key} align="start" wrap>
                    <Form.Item name={[f.name, 'role']} rules={[{ required: true }]}>
                      <Select
                        aria-label={t('field.attendeeRole')}
                        style={{ width: 200 }}
                        options={ATTENDEE_ROLES.map((r) => ({ value: r, label: t(`role.${r}`) }))}
                      />
                    </Form.Item>
                    <Form.Item name={[f.name, 'fullName']} rules={[{ required: true, whitespace: true }]}>
                      <Input aria-label={t('field.fullName')} placeholder={t('field.fullName')} style={{ width: 200 }} />
                    </Form.Item>
                    <Form.Item name={[f.name, 'attended']} valuePropName="checked">
                      <Checkbox>{t('field.attended')}</Checkbox>
                    </Form.Item>
                    <Button type="link" danger onClick={() => remove(f.name)}>
                      {t('remove')}
                    </Button>
                  </Space>
                ))}
                <Form.ErrorList errors={errors} />
                <Button onClick={() => add({ role: 'OTHER', fullName: '' })}>{t('addAttendee')}</Button>
              </Card>
            )}
          </Form.List>
          <Form.Item
            name="unionRepresentativeNote"
            label={t('field.unionNote')}
            extra={unionInvited ? undefined : t('detail.unionHint')}
            rules={[{ required: !unionInvited, whitespace: true, message: t('errors.union-representative-required') }]}
          >
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </FormDrawer>

      <FormDrawer
        open={drawer === 'proposal'}
        onClose={() => setDrawer(null)}
        title={t('detail.propose')}
        onSubmit={() => void savePropose()}
        submitting={actions.propose.isPending}
        error={actions.propose.error}
      >
        <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('detail.noFine')} />
        <Form form={proposalForm} layout="vertical" initialValues={{ extend: false, decisionDate: dayjs() }}>
          <Form.Item name="sanctionCode" label={t('field.sanction')} rules={[{ required: true }]}>
            <Select aria-label={t('field.sanction')} options={SANCTIONS.map((s) => ({ value: s, label: t(`sanction.${s}`) }))} />
          </Form.Item>
          {sanction === 'EXTEND_RAISE' ? (
            <Form.Item name="sanctionMonths" label={t('field.sanctionMonths')} rules={[{ required: true }]}>
              <InputNumber min={1} max={MAX_EXTEND_RAISE_MONTHS} precision={0} />
            </Form.Item>
          ) : null}
          <Space size="middle" wrap>
            <Form.Item name="decisionDate" label={t('field.decisionDate')}>
              <DatePicker format={DATE_FORMAT} />
            </Form.Item>
            <Form.Item name="sanctionFrom" label={t('field.sanctionFrom')}>
              <DatePicker format={DATE_FORMAT} />
            </Form.Item>
          </Space>
          <Form.Item name="extend" valuePropName="checked">
            <Checkbox>{t('field.extendLimitation')}</Checkbox>
          </Form.Item>
          {extend ? (
            <>
              <Space size="middle" wrap>
                <Form.Item name="forbiddenPeriodEnd" label={t('field.forbiddenPeriodEnd')} rules={[{ required: true }]}>
                  <DatePicker format={DATE_FORMAT} />
                </Form.Item>
                <Form.Item name="limitationExtendedTo" label={t('field.limitationExtendedTo')} rules={[{ required: true }]}>
                  <DatePicker format={DATE_FORMAT} />
                </Form.Item>
              </Space>
              <Form.Item name="limitationExtensionReason" label={t('field.limitationExtensionReason')} rules={[{ required: true, whitespace: true }]}>
                <Input.TextArea rows={2} />
              </Form.Item>
            </>
          ) : null}
          <SignatoryFields />
        </Form>
      </FormDrawer>

      <ReasonDrawer
        open={drawer === 'cancel'}
        title={t('detail.cancel')}
        label={t('field.cancelReason')}
        onClose={() => setDrawer(null)}
        onSubmit={(r) => void reasonAction('cancel', r)}
        submitting={actions.cancel.isPending}
        error={actions.cancel.error}
      />
      <ReasonDrawer
        open={drawer === 'expunge'}
        title={t('detail.expungeEarly')}
        label={t('field.expungeNote')}
        hint={t('detail.expungeHint')}
        onClose={() => setDrawer(null)}
        onSubmit={(r) => void reasonAction('expunge', r)}
        submitting={actions.expunge.isPending}
        error={actions.expunge.error}
      />
      <ReasonDrawer
        open={drawer === 'close'}
        title={t('detail.close')}
        label={t('field.closeReason')}
        hint={t('detail.closeHint')}
        onClose={() => setDrawer(null)}
        onSubmit={(r) => void reasonAction('close', r)}
        submitting={actions.close.isPending}
        error={actions.close.error}
      />
      <LiabilityDrawer open={drawer === 'liability'} onClose={() => setDrawer(null)} employmentId={c.employmentId} disciplineCaseId={c.id} />
      {offerSeparation ? (
        <StartSeparationDrawer
          open={drawer === 'separation'}
          onClose={() => setDrawer(null)}
          employmentId={c.employmentId}
          legalEntityId={c.legalEntityId}
          initial={{ legalGroundCode: 'DISMISSAL' }}
          notice={t('detail.separationNotice', { no: c.decisionNo ?? '' })}
        />
      ) : null}
    </div>
  );
}

