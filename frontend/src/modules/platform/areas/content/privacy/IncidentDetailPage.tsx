import { useState } from 'react';
import { Alert, Button, Card, Checkbox, Col, Input, List, Modal, Row, Select, Space, Tabs, Tag, Timeline, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { TenantSelect, useHasRole } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { CONTENT_NS } from '../i18n';
import { CHECKLIST, NOTICE_CHANNELS, privacyApi, type AffectedTenant, type IncidentEntry, type IncidentView, type TransitionAction } from './api';
import { useIncident, useIncidentMutation, useNoticeTemplates } from './queries';
import { AuthorityClock, SEVERITY_COLOURS } from './IncidentsPage';

/** Which transitions an incident in a status offers (`IncidentService.transition`). */
export function transitionsOf(v: IncidentView): TransitionAction[] {
  const i = v.incident;
  const out: TransitionAction[] = [];
  if (i.status === 'DETECTED') out.push('CONFIRM', 'CONTAIN', 'NOT_A_BREACH');
  if (i.status === 'CONFIRMED') out.push('CONTAIN');
  if (i.personalDataBreach && !i.authorityNotifiedAt && i.status !== 'CLOSED' && i.status !== 'NOT_A_BREACH') out.push('AUTHORITY_NOTIFIED');
  // a personal-data breach closes only after the authority notice is recorded
  if ((i.status === 'CONFIRMED' || i.status === 'CONTAINED') && (!i.personalDataBreach || i.authorityNotifiedAt)) out.push('CLOSE');
  return out;
}

/** One incident: 72 h clock, checklist, timeline and evidence, affected tenants and their notices, A05 notice. */
export function IncidentDetailPage({ incidentId }: { incidentId: UUID }) {
  const { t } = useTranslation(CONTENT_NS);
  const labels = useStatusLabels();
  const q = useIncident(incidentId);
  const v = q.data;
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!v) return <Card loading />;
  const i = v.incident;
  return (
    <div>
      <PageHeader title={i.title} breadcrumb={[{ label: t('inc.title'), to: '/platform/incidents' }, { label: i.title }]} extra={<TransitionButtons view={v} />}>
        <Space wrap>
          <StatusTag status={i.status} labels={labels} />
          <Tag color={SEVERITY_COLOURS[i.severity]}>{t(`inc.severityValue.${i.severity}`)}</Tag>
          <AuthorityClock view={v} />
        </Space>
      </PageHeader>
      {v.countdown.authorityOverdue && !i.authorityNotifiedAt ? <Alert type="error" showIcon style={{ marginBottom: 16 }} message={t('inc.overdueBanner')} /> : null}
      <DescriptionList
        style={{ marginBottom: 16 }}
        items={[
          { label: t('inc.detectedAt'), value: formatDateTime(i.detectedAt) },
          { label: t('inc.confirmedAt'), value: i.confirmedAt ? formatDateTime(i.confirmedAt) : null },
          { label: t('inc.containedAt'), value: i.containedAt ? formatDateTime(i.containedAt) : null },
          { label: t('inc.closedAt'), value: i.closedAt ? formatDateTime(i.closedAt) : null },
          { label: t('inc.authorityDue'), value: v.countdown.authorityNoticeDueAt ? formatDateTime(v.countdown.authorityNoticeDueAt) : null },
          { label: t('inc.authorityReference'), value: i.authorityReference },
          { label: t('inc.tenantDue'), value: v.countdown.tenantNoticeDueAt ? `${formatDateTime(v.countdown.tenantNoticeDueAt)}${v.countdown.tenantHoursLeft != null ? ` (${t('inc.hoursLeft', { count: v.countdown.tenantHoursLeft })})` : ''}` : null },
          { label: t('inc.personalDataBreach'), value: i.personalDataBreach ? t('common.yes') : t('common.no') },
          { label: t('inc.dataCategories'), value: i.dataCategories.map((c) => <Tag key={c}>{c}</Tag>) },
          { label: t('inc.affectedSubjects'), value: i.affectedSubjectsEstimate },
          { label: t('inc.description'), value: i.description, span: 3 },
        ]}
      />
      <Tabs
        items={[
          {
            key: 'response',
            label: t('inc.tabResponse'),
            children: (
              <Row gutter={16}>
                <Col xs={24} lg={10}>
                  <ChecklistCard view={v} />
                </Col>
                <Col xs={24} lg={14}>
                  <LogCard view={v} kind="timeline" />
                  <LogCard view={v} kind="evidence" />
                </Col>
              </Row>
            ),
          },
          { key: 'tenants', label: t('inc.tabTenants', { count: v.tenants.length }), children: <TenantsTab view={v} /> },
          { key: 'notices', label: t('inc.tabNotices'), children: <NoticesTab id={i.id} /> },
        ]}
      />
    </div>
  );
}

function TransitionButtons({ view }: { view: IncidentView }) {
  const { t } = useTranslation(CONTENT_NS);
  const feedback = useFeedback();
  const allowed = useHasRole(R.SECURITY_OFFICER);
  const transition = useIncidentMutation(view.incident.id, (b: { action: TransitionAction; note?: string | null; authorityReference?: string | null }) =>
    privacyApi.transition(view.incident.id, b),
  );
  const [action, setAction] = useState<TransitionAction | null>(null);
  const [note, setNote] = useState('');
  const [ref, setRef] = useState('');
  if (!allowed) return null;
  const actions = transitionsOf(view);
  return (
    <>
      {actions.map((a) => (
        <Button key={a} type={a === 'AUTHORITY_NOTIFIED' ? 'primary' : 'default'} danger={a === 'CONFIRM'} onClick={() => setAction(a)}>
          {t(`inc.action.${a}`)}
        </Button>
      ))}
      <Modal
        open={action !== null}
        title={action ? t(`inc.action.${action}`) : ''}
        okText={t('common.confirm')}
        okButtonProps={{ disabled: action === 'AUTHORITY_NOTIFIED' && !ref.trim(), loading: transition.isPending }}
        onCancel={() => setAction(null)}
        destroyOnHidden
        onOk={async () => {
          if (!action) return;
          try {
            await transition.mutateAsync({ action, note: note.trim() || null, authorityReference: action === 'AUTHORITY_NOTIFIED' ? ref.trim() : null });
            feedback.done();
            setAction(null);
            setNote('');
            setRef('');
          } catch {
            // shown in the modal
          }
        }}
      >
        {transition.error ? <ProblemAlert error={transition.error} style={{ marginBottom: 12 }} /> : null}
        {action === 'AUTHORITY_NOTIFIED' ? (
          <>
            <Typography.Paragraph type="secondary">{t('inc.authorityRefHint')}</Typography.Paragraph>
            <Input aria-label={t('inc.authorityReference')} placeholder={t('inc.authorityReference')} value={ref} onChange={(e) => setRef(e.target.value)} style={{ marginBottom: 12 }} />
          </>
        ) : null}
        <Input.TextArea rows={3} aria-label={t('inc.note')} placeholder={t('inc.note')} value={note} onChange={(e) => setNote(e.target.value)} />
      </Modal>
    </>
  );
}

function ChecklistCard({ view }: { view: IncidentView }) {
  const { t } = useTranslation(CONTENT_NS);
  const feedback = useFeedback();
  const allowed = useHasRole(R.SECURITY_OFFICER);
  const mark = useIncidentMutation(view.incident.id, (item: string) => privacyApi.note(view.incident.id, 'checklist', { reference: item }));
  const list = view.incident.checklist ?? {};
  return (
    <Card size="small" title={t('inc.checklist')} style={{ marginBottom: 16 }}>
      <List
        size="small"
        dataSource={[...CHECKLIST]}
        renderItem={(item) => {
          const done = list[item];
          return (
            <List.Item>
              <Checkbox
                checked={!!done}
                disabled={!!done || !allowed || mark.isPending}
                onChange={async () => {
                  try {
                    await mark.mutateAsync(item);
                    feedback.done();
                  } catch (e) {
                    feedback.failed(e);
                  }
                }}
              >
                {t(`inc.checklistItem.${item}`)}
              </Checkbox>
              {done ? <Typography.Text type="secondary">{formatDateTime(done)}</Typography.Text> : null}
            </List.Item>
          );
        }}
      />
    </Card>
  );
}

function LogCard({ view, kind }: { view: IncidentView; kind: 'timeline' | 'evidence' }) {
  const { t } = useTranslation(CONTENT_NS);
  const feedback = useFeedback();
  const allowed = useHasRole(R.SECURITY_OFFICER);
  const add = useIncidentMutation(view.incident.id, (b: { note?: string | null; reference?: string | null }) => privacyApi.note(view.incident.id, kind, b));
  const [note, setNote] = useState('');
  const [ref, setRef] = useState('');
  const entries: IncidentEntry[] = (kind === 'timeline' ? view.incident.timeline : view.incident.evidence) ?? [];
  return (
    <Card size="small" title={t(`inc.${kind}`)} style={{ marginBottom: 16 }}>
      {entries.length ? (
        <Timeline
          items={entries.map((e, idx) => ({
            key: idx,
            children: (
              <div>
                <Typography.Text type="secondary">
                  {formatDateTime(e.at)} · {t(`inc.entryKind.${e.kind}`, { defaultValue: e.kind })}
                </Typography.Text>
                {e.note ? <div>{e.note}</div> : null}
                {e.reference ? <Typography.Text code>{e.reference}</Typography.Text> : null}
              </div>
            ),
          }))}
        />
      ) : (
        <Typography.Paragraph type="secondary">{t('common.empty')}</Typography.Paragraph>
      )}
      {allowed ? (
        <Space.Compact style={{ width: '100%' }}>
          <Input aria-label={t(`inc.${kind}Note`)} placeholder={t(`inc.${kind}Note`)} value={note} onChange={(e) => setNote(e.target.value)} />
          <Input aria-label={t('inc.reference')} placeholder={t('inc.reference')} value={ref} onChange={(e) => setRef(e.target.value)} style={{ maxWidth: 200 }} />
          <Button
            loading={add.isPending}
            disabled={!note.trim() && !ref.trim()}
            onClick={async () => {
              try {
                await add.mutateAsync({ note: note.trim() || null, reference: ref.trim() || null });
                setNote('');
                setRef('');
                feedback.saved();
              } catch (e) {
                feedback.failed(e);
              }
            }}
          >
            {t('inc.add')}
          </Button>
        </Space.Compact>
      ) : null}
    </Card>
  );
}

function TenantsTab({ view }: { view: IncidentView }) {
  const { t } = useTranslation(CONTENT_NS);
  const feedback = useFeedback();
  const allowed = useHasRole(R.SECURITY_OFFICER);
  const id = view.incident.id;
  const addTenants = useIncidentMutation(id, (ids: UUID[]) => privacyApi.addTenants(id, ids));
  const notify = useIncidentMutation(id, ({ tenantId, channel }: { tenantId: UUID; channel: string }) => privacyApi.notifyTenant(id, tenantId, channel));
  const [adding, setAdding] = useState<UUID[]>([]);
  const [channels, setChannels] = useState<Record<string, string>>({});
  const confirmed = !!view.incident.confirmedAt;
  return (
    <>
      {allowed ? (
        <Space wrap style={{ marginBottom: 12 }}>
          <TenantSelect mode="multiple" aria-label={t('inc.addTenants')} placeholder={t('inc.addTenants')} style={{ width: 360 }} value={adding} onChange={(v) => setAdding((v as UUID[]) ?? [])} />
          <Button
            disabled={!adding.length}
            loading={addTenants.isPending}
            onClick={async () => {
              try {
                await addTenants.mutateAsync(adding);
                setAdding([]);
                feedback.saved();
              } catch (e) {
                feedback.failed(e);
              }
            }}
          >
            {t('inc.add')}
          </Button>
        </Space>
      ) : null}
      {!confirmed ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('inc.notifyAfterConfirm')} /> : null}
      <DataTable<AffectedTenant>
        rowKey="tenantId"
        data={view.tenants}
        columns={[
          { title: t('support.tenant'), key: 'name', render: (_: unknown, a) => a.tenantName ?? a.tenantId.slice(0, 8) },
          { title: t('inc.noticeDue'), dataIndex: 'noticeDueAt', render: (d?: string | null) => (d ? formatDateTime(d) : '—') },
          {
            title: t('inc.notifiedAt'),
            key: 'notified',
            render: (_: unknown, a) => (a.notifiedAt ? `${formatDateTime(a.notifiedAt)} · ${t(`inc.channel.${a.noticeChannel ?? 'EMAIL'}`)}` : <Tag color="orange">{t('inc.notNotified')}</Tag>),
          },
          ...(allowed
            ? [
                {
                  title: '',
                  key: 'actions',
                  render: (_: unknown, a: AffectedTenant) =>
                    a.notifiedAt ? null : (
                      <Space.Compact>
                        <Select
                          size="small"
                          aria-label={t('inc.channelLabel')}
                          style={{ width: 130 }}
                          value={channels[a.tenantId] ?? 'EMAIL'}
                          onChange={(c) => setChannels({ ...channels, [a.tenantId]: c })}
                          options={NOTICE_CHANNELS.map((c) => ({ value: c, label: t(`inc.channel.${c}`) }))}
                        />
                        <Button
                          size="small"
                          disabled={!confirmed}
                          loading={notify.isPending}
                          onClick={async () => {
                            try {
                              await notify.mutateAsync({ tenantId: a.tenantId, channel: channels[a.tenantId] ?? 'EMAIL' });
                              feedback.done();
                            } catch (e) {
                              feedback.failed(e);
                            }
                          }}
                        >
                          {t('inc.recordNotice')}
                        </Button>
                      </Space.Compact>
                    ),
                },
              ]
            : []),
        ]}
      />
    </>
  );
}

function NoticesTab({ id }: { id: UUID }) {
  const { t } = useTranslation(CONTENT_NS);
  const q = useNoticeTemplates(id, true);
  if (q.error) return <ProblemAlert error={q.error} />;
  const pre = (s?: string) => <pre style={{ whiteSpace: 'pre-wrap', background: '#fafafa', padding: 12, margin: 0 }}>{s}</pre>;
  return (
    <>
      <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('inc.verifyLegal')} />
      <Card size="small" loading={q.isLoading} title={t('inc.tenantNoticeVi')} style={{ marginBottom: 12 }}>
        {pre(q.data?.tenantNoticeVi)}
      </Card>
      <Card size="small" loading={q.isLoading} title={t('inc.tenantNoticeEn')} style={{ marginBottom: 12 }}>
        {pre(q.data?.tenantNoticeEn)}
      </Card>
      <Card size="small" loading={q.isLoading} title={t('inc.authorityNoticeVi')}>
        {pre(q.data?.authorityNoticeVi)}
      </Card>
    </>
  );
}
