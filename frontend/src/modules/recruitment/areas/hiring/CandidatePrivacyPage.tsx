import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, Space, Table } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, ISO_DATE } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { hiringApi, type CalendarEventRef, type LegalHold, type RetentionResult } from './api';
import { useHolds, usePrivacyActions } from './queries';
import { NS, ReasonButton } from './components';
import { PortalLinkButton } from '../public/PortalLinkButton';
import { PUBLIC_NS } from '../public/i18n';

/** What the DPO still has to delete by hand for one candidate (anonymisation result or a later lookup). */
interface Remaining {
  status: string;
  retained: string[];
  documents?: number;
  calendarEvents: CalendarEventRef[];
}

/**
 * D-rec-r2-dev2-05: Google / M365 events of the candidate's interviews, which the calendar connector cannot delete yet.
 * Listed with provider and event id only (no candidate data) so the DPO can delete them in the calendar.
 */
function RemainingItems({ value }: { value: Remaining }) {
  const { t } = useTranslation(NS);
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      <Alert
        type={value.status === 'HELD' ? 'warning' : 'info'}
        showIcon
        message={t(`privacy.remaining.status.${value.status}`, { defaultValue: value.status })}
        description={
          <>
            {value.documents != null ? <div>{t('privacy.remaining.documents', { n: value.documents })}</div> : null}
            {value.retained.map((r) => (
              <div key={r}>{r}</div>
            ))}
            <div>
              {value.calendarEvents.length
                ? t('privacy.remaining.calendarHint', { n: value.calendarEvents.length })
                : t('privacy.remaining.calendarNone')}
            </div>
          </>
        }
      />
      {value.calendarEvents.length ? (
        <Table<CalendarEventRef>
          rowKey={(e) => `${e.interviewId}:${e.provider}:${e.externalEventId}`}
          size="small"
          pagination={false}
          dataSource={value.calendarEvents}
          columns={[
            { title: t('privacy.remaining.provider'), render: (_, e) => t(`privacy.remaining.providers.${e.provider}`, { defaultValue: e.provider }) },
            { title: t('privacy.remaining.eventId'), dataIndex: 'externalEventId' },
            { title: t('privacy.remaining.interviewId'), dataIndex: 'interviewId' },
            { title: t('privacy.remaining.scheduledAt'), render: (_, e) => formatDateTime(e.scheduledStartAt) },
            { title: t('privacy.remaining.interviewStatus'), dataIndex: 'interviewStatus' },
          ]}
        />
      ) : null}
    </Space>
  );
}

/** `/recruitment/candidate-privacy`: legal holds (BR-REC-062) and the retention run (BR-REC-061, NFR-REC-009). */
export function CandidatePrivacyPage() {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const holds = useHolds();
  const actions = usePrivacyActions();
  const [result, setResult] = useState<RetentionResult | null>(null);
  const [form] = Form.useForm<{ candidateId: string; reason: string; reviewOn?: Dayjs | null }>();
  const [lookupId, setLookupId] = useState('');
  const [remaining, setRemaining] = useState<Remaining | null>(null);

  const retention = (dryRun: boolean) =>
    actions.retention.mutateAsync(dryRun).then(setResult).catch(feedback.failed);
  const lookup = () =>
    actions.leftovers
      .mutateAsync(lookupId.trim())
      .then((l) => setRemaining({ status: l.candidateStatus, retained: [], documents: l.documents, calendarEvents: l.calendarEvents }))
      .catch(feedback.failed);
  const anonymise = () =>
    actions.anonymise
      .mutateAsync(lookupId.trim())
      .then((a) => setRemaining({ status: a.status, retained: a.retained, calendarEvents: a.calendarEvents ?? [] }))
      .catch(feedback.failed);

  return (
    <div>
      <PageHeader title={t('privacy.title')} subTitle={t('privacy.subTitle')} />
      <PermissionGate anyOf={P.LEGAL_HOLD_UPDATE}>
        <Card size="small" title={t('privacy.placeHold')} style={{ marginBottom: 16 }}>
          <Form
            form={form}
            layout="inline"
            onFinish={(v) =>
              actions.place
                .mutateAsync({ candidateId: v.candidateId.trim(), reason: v.reason, reviewOn: v.reviewOn ? v.reviewOn.format(ISO_DATE) : null })
                .then(() => {
                  feedback.done(t('privacy.placed'));
                  form.resetFields();
                })
                .catch(feedback.failed)
            }
          >
            <Form.Item name="candidateId" label={t('privacy.candidateId')} rules={[{ required: true }]}>
              <Input style={{ width: 320 }} />
            </Form.Item>
            <Form.Item name="reason" label={t('common.reason')} rules={[{ required: true, message: t('common.reasonRequired') }]}>
              <Input style={{ width: 280 }} />
            </Form.Item>
            <Form.Item name="reviewOn" label={t('privacy.reviewOn')}>
              <DatePicker />
            </Form.Item>
            <Button htmlType="submit" type="primary" loading={actions.place.isPending}>
              {t('privacy.placeHold')}
            </Button>
          </Form>
        </Card>
      </PermissionGate>
      <Card size="small" title={t('privacy.holds')} style={{ marginBottom: 16 }}>
        {holds.error ? <ProblemAlert error={holds.error} style={{ marginBottom: 12 }} /> : null}
        <Table<LegalHold>
          rowKey="id"
          size="middle"
          loading={holds.isLoading}
          dataSource={holds.data ?? []}
          pagination={false}
          columns={[
            { title: t('privacy.candidateId'), dataIndex: 'candidateId' },
            { title: t('common.reason'), dataIndex: 'reason' },
            { title: t('privacy.reviewOn'), render: (_, h) => formatDate(h.reviewOn) },
            { title: t('common.date'), render: (_, h) => formatDateTime(h.placedAt) },
            {
              title: t('common.actions'),
              render: (_, h) => (
                <PermissionGate anyOf={P.LEGAL_HOLD_UPDATE}>
                  <ReasonButton
                    size="small"
                    label={t('privacy.release')}
                    onConfirm={(reason) =>
                      actions.release.mutateAsync({ holdId: h.id, reason }).then(() => feedback.done(t('privacy.released'))).catch(feedback.failed)
                    }
                  />
                </PermissionGate>
              ),
            },
          ]}
        />
      </Card>
      <PermissionGate anyOf={[P.PRIVACY_VIEW, P.PRIVACY_UPDATE]}>
        <Card size="small" title={t('privacy.remaining.title')} style={{ marginBottom: 16 }}>
          <Space direction="vertical" style={{ width: '100%' }}>
            <Space wrap>
              <Input
                aria-label={t('privacy.candidateId')}
                placeholder={t('privacy.candidateId')}
                style={{ width: 320 }}
                value={lookupId}
                onChange={(e) => setLookupId(e.target.value)}
              />
              <PermissionGate anyOf={P.PRIVACY_VIEW}>
                <Button disabled={!lookupId.trim()} loading={actions.leftovers.isPending} onClick={() => void lookup()}>
                  {t('privacy.remaining.lookup')}
                </Button>
              </PermissionGate>
              <PermissionGate anyOf={P.PRIVACY_UPDATE}>
                <ConfirmButton danger disabled={!lookupId.trim()} title={t('privacy.remaining.anonymiseConfirm')} onConfirm={anonymise}>
                  {t('privacy.remaining.anonymise')}
                </ConfirmButton>
              </PermissionGate>
            </Space>
            <PermissionGate anyOf={P.PRIVACY_UPDATE}>
              {lookupId.trim() ? (
                <PortalLinkButton key={lookupId.trim()} label={t('link.privacy', { ns: PUBLIC_NS })} issue={() => hiringApi.privacyPortalLink(lookupId.trim())} />
              ) : null}
            </PermissionGate>
            {remaining ? <RemainingItems value={remaining} /> : null}
          </Space>
        </Card>
      </PermissionGate>
      <PermissionGate anyOf={P.PRIVACY_UPDATE}>
        <Card size="small" title={t('privacy.retention')}>
          <Space direction="vertical" style={{ width: '100%' }}>
            <Space>
              <Button loading={actions.retention.isPending} onClick={() => void retention(true)}>
                {t('privacy.dryRun')}
              </Button>
              <ConfirmButton danger title={t('privacy.applyConfirm')} onConfirm={() => retention(false)}>
                {t('privacy.apply')}
              </ConfirmButton>
            </Space>
            {result ? (
              <Alert
                type={result.dryRun ? 'info' : 'success'}
                showIcon
                message={t('privacy.result', { eligible: result.eligible, held: result.held, applied: result.applied })}
              />
            ) : null}
          </Space>
        </Card>
      </PermissionGate>
    </div>
  );
}
