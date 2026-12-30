import { useState } from 'react';
import { Alert, Button, DatePicker, Form, Input, InputNumber, Modal, Select, Space, Table, Tabs, Typography } from 'antd';
import type { Dayjs } from 'dayjs';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import {
  INTERVIEW_TYPES,
  PANEL_ROLES,
  RENEGOTIABLE,
  selectionApi,
  type AssessmentView,
  type InterviewType,
  type InterviewView,
  type OfferView,
  type PanelRole,
  type Warning,
} from './api';
import { InterviewWhen, NS, StatusTag } from './components';
import { draftFrom, OfferDraftForm } from './OfferPages';
import { useAssessments, useCreateOffer, useInterviewActions, useInterviews, useOffers, useScorecards } from './queries';
import { PortalLinkButton } from '../public/PortalLinkButton';

interface ScheduleForm {
  interviewType: InterviewType;
  roundNo?: number;
  startAt: Dayjs;
  durationMinutes?: number;
  locationText?: string;
  panel: { userAccountId: UUID; panelRole: PanelRole }[];
}

/**
 * The selection steps of one application: interviews (schedule, cancel, mark held, panel scorecards), assessments and
 * offer versions (create a draft, or a new version after a closed one). Linked from the application page (Dev2).
 */
export function ApplicationSelectionPage({ applicationId }: { applicationId: UUID }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const canInterviews = usePermission(P.INTERVIEW_VIEW);
  const canAssessments = usePermission(P.ASSESSMENT_VIEW);
  const canOffers = usePermission(P.OFFER_VIEW);
  const interviews = useInterviews(applicationId, canInterviews);
  const assessments = useAssessments(applicationId, canAssessments);
  const offers = useOffers(applicationId, canOffers);
  const interviewActions = useInterviewActions(applicationId);
  const createOffer = useCreateOffer(applicationId);
  const [dialog, setDialog] = useState<'schedule' | 'offer' | 'cancel' | null>(null);
  const [selected, setSelected] = useState<UUID | null>(null);
  const [warnings, setWarnings] = useState<Warning[]>([]);
  const scorecards = useScorecards(dialog === null ? selected : null);
  const [scheduleForm] = Form.useForm<ScheduleForm>();
  const [offerForm] = Form.useForm();
  const [cancelForm] = Form.useForm<{ reasonCode: string }>();

  const latest = offers.data?.[offers.data.length - 1];
  const canNewOffer = !latest || RENEGOTIABLE.includes(latest.status);

  const onSchedule = async () => {
    const v = await scheduleForm.validateFields().catch(() => null);
    if (!v) return;
    try {
      const out = await interviewActions.create.mutateAsync({
        interviewType: v.interviewType,
        roundNo: v.roundNo ?? null,
        startAt: v.startAt.toISOString(),
        durationMinutes: v.durationMinutes ?? null,
        locationText: v.locationText ?? null,
        panel: v.panel ?? [],
      });
      setWarnings(out.warnings);
      setDialog(null);
      fb.done(t('app.scheduled'));
    } catch (e) {
      fb.failed(e);
    }
  };
  const onCancel = async () => {
    const v = await cancelForm.validateFields().catch(() => null);
    if (!v || !selected) return;
    try {
      await interviewActions.cancel.mutateAsync({ id: selected, reasonCode: v.reasonCode });
      setDialog(null);
      fb.done(t('app.cancelled'));
    } catch (e) {
      fb.failed(e);
    }
  };
  const onOffer = async () => {
    const v = await offerForm.validateFields().catch(() => null);
    if (!v) return;
    try {
      await createOffer.mutateAsync(draftFrom(v));
      setDialog(null);
      fb.done(t('app.offerCreated'));
    } catch (e) {
      fb.failed(e);
    }
  };

  const tabs = [];
  if (canInterviews) {
    tabs.push({
      key: 'interviews',
      label: t('app.tabInterviews'),
      children: (
        <Space direction="vertical" style={{ width: '100%' }}>
          <PermissionGate anyOf={[P.INTERVIEW_MANAGE]}>
            <Button type="primary" onClick={() => setDialog('schedule')}>
              {t('app.schedule')}
            </Button>
          </PermissionGate>
          {warnings.length > 0 ? (
            <Alert type="warning" showIcon message={t('app.warnings')} description={warnings.map((w) => w.message).join('; ')} />
          ) : null}
          <DataTable<InterviewView>
            data={interviews.data}
            isLoading={interviews.isLoading}
            error={interviews.error}
            columns={[
              { title: t('field.round'), dataIndex: 'roundNo', width: 70 },
              { title: t('field.type'), dataIndex: 'interviewType', render: (v: string) => t(`type.${v}`) },
              { title: t('field.start'), key: 'start', render: (_: unknown, r) => <InterviewWhen interview={r} /> },
              { title: t('field.panel'), key: 'panel', render: (_: unknown, r) => r.panel.map((p) => p.displayName).join(', ') },
              { title: t('field.status'), dataIndex: 'status', render: (v: string) => <StatusTag status={v} /> },
              {
                key: 'actions',
                render: (_: unknown, r) => (
                  <Space>
                    <PermissionGate anyOf={[P.SCORECARD_VIEW]}>
                      <Button size="small" onClick={() => setSelected(r.id)}>
                        {t('app.scorecards')}
                      </Button>
                    </PermissionGate>
                    <PermissionGate anyOf={[P.INTERVIEW_MANAGE]}>
                      {r.status === 'PROPOSED' ? <PortalLinkButton size="small" issue={() => selectionApi.interviewPortalLink(r.id)} /> : null}
                      {r.status === 'SCHEDULED' ? (
                        <>
                          <Button size="small" onClick={() => interviewActions.complete.mutateAsync(r.id).catch(fb.failed)}>
                            {t('app.complete')}
                          </Button>
                          <Button
                            size="small"
                            danger
                            onClick={() => {
                              setSelected(r.id);
                              setDialog('cancel');
                            }}
                          >
                            {t('app.cancel')}
                          </Button>
                        </>
                      ) : null}
                    </PermissionGate>
                  </Space>
                ),
              },
            ]}
          />
          {selected && scorecards.data ? (
            <Table
              size="small"
              rowKey="id"
              pagination={false}
              title={() => <Typography.Text strong>{t('app.scorecards')}</Typography.Text>}
              dataSource={scorecards.data.scorecards}
              columns={[
                { title: t('field.panel'), dataIndex: 'displayName' },
                {
                  title: t('field.recommendation'),
                  dataIndex: 'overallRecommendation',
                  render: (v: string | null) => (v ? t(`recommendation.${v}`) : '—'),
                },
                { title: t('field.comment'), dataIndex: 'comment' },
                { title: t('field.status'), dataIndex: 'status', render: (v: string) => <StatusTag status={v} /> },
              ]}
            />
          ) : null}
        </Space>
      ),
    });
  }
  if (canAssessments) {
    tabs.push({
      key: 'assessments',
      label: t('app.tabAssessments'),
      children: (
        <DataTable<AssessmentView>
          data={assessments.data}
          isLoading={assessments.isLoading}
          error={assessments.error}
          columns={[
            { title: t('field.assessment'), dataIndex: 'assessmentName' },
            { title: t('field.due'), dataIndex: 'dueAt', render: (v: string | null) => formatDateTime(v) },
            {
              title: t('field.score'),
              key: 'score',
              render: (_: unknown, r) => (r.score !== null ? `${r.score}${r.maxScore !== null ? ` / ${r.maxScore}` : ''}` : '—'),
            },
            { title: t('field.result'), dataIndex: 'result' },
            { title: t('field.status'), dataIndex: 'status', render: (v: string) => <StatusTag status={v} /> },
          ]}
        />
      ),
    });
  }
  if (canOffers) {
    tabs.push({
      key: 'offers',
      label: t('app.tabOffers'),
      children: (
        <Space direction="vertical" style={{ width: '100%' }}>
          <PermissionGate anyOf={[P.OFFER_MANAGE]}>
            {canNewOffer ? (
              <Button type="primary" onClick={() => setDialog('offer')}>
                {latest ? t('app.newVersion') : t('app.newOffer')}
              </Button>
            ) : null}
          </PermissionGate>
          <DataTable<OfferView>
            data={offers.data}
            isLoading={offers.isLoading}
            error={offers.error}
            columns={[
              {
                title: t('field.version'),
                dataIndex: 'offerVersion',
                render: (v: number, r) => (
                  <Link to="/recruitment/offers/$offerId" params={{ offerId: r.id }}>
                    v{v}
                  </Link>
                ),
              },
              { title: t('field.startDate'), dataIndex: 'startDate', render: (v: string) => formatDate(v) },
              { title: t('field.salaryBasis'), dataIndex: 'salaryBasis' },
              { title: t('field.expiresOn'), dataIndex: 'expiresOn', render: (v: string | null) => formatDate(v) },
              { title: t('field.status'), dataIndex: 'status', render: (v: string) => <StatusTag status={v} /> },
            ]}
          />
        </Space>
      ),
    });
  }

  return (
    <>
      <PageHeader title={t('app.title')} />
      <Tabs items={tabs} />
      <Modal open={dialog === 'schedule'} title={t('app.schedule')} onOk={onSchedule} onCancel={() => setDialog(null)} destroyOnHidden>
        <Form form={scheduleForm} layout="vertical" initialValues={{ interviewType: 'ONSITE', durationMinutes: 60, panel: [] }}>
          <Form.Item name="interviewType" label={t('field.type')} rules={[{ required: true }]}>
            <Select options={INTERVIEW_TYPES.map((v) => ({ value: v, label: t(`type.${v}`) }))} />
          </Form.Item>
          <Space wrap>
            <Form.Item name="roundNo" label={t('field.round')}>
              <InputNumber min={1} />
            </Form.Item>
            <Form.Item name="startAt" label={t('field.start')} rules={[{ required: true }]}>
              <DatePicker showTime={{ format: 'HH:mm', minuteStep: 15 }} format="DD/MM/YYYY HH:mm" />
            </Form.Item>
            <Form.Item name="durationMinutes" label={t('app.duration')}>
              <InputNumber min={15} max={720} step={15} />
            </Form.Item>
          </Space>
          <Form.Item name="locationText" label={t('field.location')}>
            <Input />
          </Form.Item>
          <Form.List name="panel">
            {(fields, { add, remove }) => (
              <>
                {fields.map((f) => (
                  <Space key={f.key} align="baseline">
                    <Form.Item name={[f.name, 'userAccountId']} label={t('app.panelMember')} rules={[{ required: true }]}>
                      <Input placeholder="user account id" style={{ width: 300 }} />
                    </Form.Item>
                    <Form.Item name={[f.name, 'panelRole']} label={t('field.panel')} initialValue="INTERVIEWER">
                      <Select style={{ width: 160 }} options={PANEL_ROLES.map((r) => ({ value: r, label: t(`role.${r}`) }))} />
                    </Form.Item>
                    <Button onClick={() => remove(f.name)}>−</Button>
                  </Space>
                ))}
                <Button onClick={() => add({ panelRole: 'INTERVIEWER' })}>{t('app.addPanel')}</Button>
              </>
            )}
          </Form.List>
        </Form>
      </Modal>
      <Modal open={dialog === 'offer'} title={t('app.newOffer')} onOk={onOffer} onCancel={() => setDialog(null)} destroyOnHidden>
        <OfferDraftForm form={offerForm} />
      </Modal>
      <Modal open={dialog === 'cancel'} title={t('app.cancel')} onOk={onCancel} onCancel={() => setDialog(null)} destroyOnHidden>
        <Form form={cancelForm} layout="vertical">
          <Form.Item name="reasonCode" label={t('field.reason')} rules={[{ required: true }]}>
            <Input />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}
