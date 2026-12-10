import { useState } from 'react';
import { Alert, Button, Drawer, Form, Input, Select, Space, Switch, Tag, Timeline, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { ISOInstant, UUID } from '@/shared/api';
import { DataTable, DescriptionList, ProblemAlert, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate, TenantSelect, useTenantName } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { CONTENT_NS } from '../i18n';
import { OPERATOR_TICKET_STATUSES, minutesLeft, type StatusChange, type TicketView } from './api';
import { useRespond, useTicket, useTickets } from './queries';

const SEVERITY_COLOURS: Record<string, string> = { S1: 'red', S2: 'volcano', S3: 'gold', S4: 'default' };

/** One SLA target: met, breached, or the time left to its due instant. */
export function SlaClock({ due, done, breached }: { due?: ISOInstant | null; done?: ISOInstant | null; breached: boolean }) {
  const { t } = useTranslation(CONTENT_NS);
  if (breached) return <Tag color="red">{t('desk.breached')}</Tag>;
  if (done) return <Tag color="green">{t('desk.met', { at: formatDateTime(done) })}</Tag>;
  const left = minutesLeft(due);
  if (left === null) return <span>—</span>;
  const h = Math.floor(Math.abs(left) / 60);
  const m = Math.abs(left) % 60;
  return <Tag color={left < 60 ? 'orange' : 'blue'}>{t('desk.left', { h, m })}</Tag>;
}

/** The operator support desk: every tenant's tickets with their SLA clocks, and the operator's responses (US-SAAS-074). */
export function SupportDeskPage() {
  const { t } = useTranslation(CONTENT_NS);
  const labels = useStatusLabels();
  const tenantName = useTenantName();
  const [openOnly, setOpenOnly] = useState(true);
  const [tenantId, setTenantId] = useState<UUID | undefined>();
  const q = useTickets({ openOnly, tenantId });
  const [selected, setSelected] = useState<{ tenantId: UUID; id: UUID } | null>(null);
  return (
    <div>
      <PageHeader title={t('desk.title')} subTitle={t('desk.subTitle')} />
      <Space wrap style={{ marginBottom: 12 }}>
        <TenantSelect aria-label={t('support.tenant')} placeholder={t('support.tenant')} style={{ width: 280 }} value={tenantId} onChange={(v) => setTenantId(v as UUID | undefined)} />
        <Space>
          <Switch checked={openOnly} onChange={setOpenOnly} aria-label={t('desk.openOnly')} />
          <span>{t('desk.openOnly')}</span>
        </Space>
      </Space>
      <DataTable<TicketView>
        rowKey={(v) => v.ticket.id}
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        onRow={(v) => ({ onClick: () => setSelected({ tenantId: v.ticket.tenantId, id: v.ticket.id }), style: { cursor: 'pointer' } })}
        columns={[
          { title: t('desk.ticketNo'), key: 'no', render: (_: unknown, v) => v.ticket.ticketNo },
          { title: t('desk.severity'), key: 'severity', render: (_: unknown, v) => <Tag color={SEVERITY_COLOURS[v.ticket.severity]}>{v.ticket.severity}</Tag> },
          { title: t('support.tenant'), key: 'tenant', render: (_: unknown, v) => tenantName(v.ticket.tenantId) },
          { title: t('desk.subject'), key: 'subject', render: (_: unknown, v) => v.ticket.subject },
          { title: t('desk.module'), key: 'module', render: (_: unknown, v) => t(`desk.moduleValue.${v.ticket.moduleCode}`, { defaultValue: v.ticket.moduleCode }) },
          { title: t('common.status'), key: 'status', render: (_: unknown, v) => <StatusTag status={v.ticket.status} labels={labels} /> },
          {
            title: t('desk.firstResponse'),
            key: 'fr',
            render: (_: unknown, v) => <SlaClock due={v.ticket.firstResponseDueAt} done={v.ticket.firstResponseAt} breached={v.firstResponseBreached} />,
          },
          {
            title: t('desk.resolution'),
            key: 'res',
            render: (_: unknown, v) => <SlaClock due={v.ticket.resolutionDueAt} done={v.ticket.resolvedAt} breached={v.resolutionBreached} />,
          },
          { title: t('desk.createdAt'), key: 'created', render: (_: unknown, v) => formatDateTime(v.ticket.createdAt) },
        ]}
      />
      <TicketDrawer selected={selected} onClose={() => setSelected(null)} />
    </div>
  );
}

function TicketDrawer({ selected, onClose }: { selected: { tenantId: UUID; id: UUID } | null; onClose: () => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const labels = useStatusLabels();
  const tenantName = useTenantName();
  const q = useTicket(selected?.tenantId, selected?.id);
  const v = q.data;
  return (
    <Drawer open={!!selected} onClose={onClose} width={720} title={v ? `${v.ticket.ticketNo} · ${v.ticket.subject}` : t('desk.ticket')} destroyOnHidden>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {v ? (
        <>
          <DescriptionList
            column={1}
            style={{ marginBottom: 16 }}
            items={[
              { label: t('support.tenant'), value: tenantName(v.ticket.tenantId) },
              { label: t('common.status'), value: <StatusTag status={v.ticket.status} labels={labels} /> },
              { label: t('desk.severity'), value: v.ticket.severity },
              { label: t('desk.firstResponse'), value: <SlaClock due={v.ticket.firstResponseDueAt} done={v.ticket.firstResponseAt} breached={v.firstResponseBreached} /> },
              { label: t('desk.resolution'), value: <SlaClock due={v.ticket.resolutionDueAt} done={v.ticket.resolvedAt} breached={v.resolutionBreached} /> },
              { label: t('desk.description'), value: <Typography.Paragraph style={{ whiteSpace: 'pre-wrap', margin: 0 }}>{v.ticket.description}</Typography.Paragraph> },
              { label: t('desk.context'), value: v.ticket.context ? <pre style={{ margin: 0, whiteSpace: 'pre-wrap' }}>{JSON.stringify(v.ticket.context, null, 2)}</pre> : null },
            ]}
          />
          <Typography.Title level={5}>{t('desk.history')}</Typography.Title>
          <Timeline
            items={v.events.map((e) => ({
              key: e.id,
              color: e.actorType === 'OPERATOR' ? 'blue' : 'gray',
              children: (
                <div>
                  <Typography.Text type="secondary">
                    {formatDateTime(e.createdAt)} · {t(`desk.actor.${e.actorType}`)}
                  </Typography.Text>
                  {e.statusTo ? (
                    <div>
                      {t('desk.statusTo')} <StatusTag status={e.statusTo} labels={labels} />
                    </div>
                  ) : null}
                  {e.body ? <div style={{ whiteSpace: 'pre-wrap' }}>{e.body}</div> : null}
                </div>
              ),
            }))}
          />
          {v.ticket.status !== 'CLOSED' ? (
            <RoleGate anyOf={R.PLATFORM_OPS}>
              <RespondForm tenantId={v.ticket.tenantId} id={v.ticket.id} />
            </RoleGate>
          ) : null}
        </>
      ) : null}
    </Drawer>
  );
}

function RespondForm({ tenantId, id }: { tenantId: UUID; id: UUID }) {
  const { t } = useTranslation(CONTENT_NS);
  const labels = useStatusLabels();
  const [form] = Form.useForm<StatusChange>();
  const respond = useRespond(tenantId, id);
  const feedback = useFeedback();
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    if (!v.status && !v.comment?.trim()) return;
    try {
      await respond.mutateAsync({ status: v.status ?? null, comment: v.comment?.trim() || null });
      feedback.done(t('desk.responded'));
      form.resetFields();
    } catch {
      // shown above the form
    }
  };
  return (
    <div style={{ borderTop: '1px solid #f0f0f0', paddingTop: 12 }}>
      <Typography.Title level={5}>{t('desk.respond')}</Typography.Title>
      {respond.error ? <ProblemAlert error={respond.error} style={{ marginBottom: 12 }} /> : null}
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('desk.respondHint')} />
      <Form form={form} layout="vertical">
        <Form.Item name="comment" label={t('desk.comment')}>
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item name="status" label={t('desk.newStatus')}>
          <Select allowClear style={{ width: 240 }} options={OPERATOR_TICKET_STATUSES.map((s) => ({ value: s, label: labels[s] ?? s }))} />
        </Form.Item>
        <Button type="primary" loading={respond.isPending} onClick={() => void submit()}>
          {t('desk.send')}
        </Button>
      </Form>
    </div>
  );
}
