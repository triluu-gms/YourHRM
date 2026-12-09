import { useEffect, useState } from 'react';
import { Link, useNavigate } from '@tanstack/react-router';
import { Alert, Button, Card, Form, Input, Select, Space, Switch, Tag, Timeline, Typography } from 'antd';
import { ClockCircleOutlined, PlusOutlined, SendOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, DescriptionList, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import { SEVERITIES, TICKET_MODULES, type NewTicket, type Ticket, type TicketView } from './opsApi';
import { useCommentTicket, useOpenTicket, useTicket, useTickets } from './queries';
import { GOLIVE_NS } from './i18n';

const SEVERITY_COLOURS: Record<string, string> = { S1: 'red', S2: 'volcano', S3: 'gold', S4: 'blue' };
const STATUS_COLOURS: Record<string, string> = { OPEN: 'blue', IN_PROGRESS: 'processing', WAITING_CUSTOMER: 'orange', RESOLVED: 'green', CLOSED: 'default' };

/** "2 h 05 min" between now and `due` (negative = overdue). */
export function remaining(due: string, now = Date.now()): { minutes: number; overdue: boolean } {
  const minutes = Math.round((new Date(due).getTime() - now) / 60_000);
  return { minutes: Math.abs(minutes), overdue: minutes < 0 };
}

function useNow(intervalMs = 60_000) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), intervalMs);
    return () => clearInterval(id);
  }, [intervalMs]);
  return now;
}

/** One SLA target: met / breached when it has been reached, else the time left (or overdue). */
function SlaClock({ due, reachedAt, breached, label }: { due: string; reachedAt?: string | null; breached: boolean; label: string }) {
  const { t } = useTranslation(GOLIVE_NS);
  const now = useNow();
  let text: string;
  let color: string;
  if (reachedAt) {
    text = breached ? t('tickets.slaMissed') : t('tickets.slaMet');
    color = breached ? 'red' : 'green';
  } else {
    const r = remaining(due, now);
    const span = t('tickets.duration', { h: Math.floor(r.minutes / 60), m: r.minutes % 60 });
    text = r.overdue || breached ? t('tickets.overdue', { span }) : t('tickets.left', { span });
    color = r.overdue || breached ? 'red' : r.minutes < 60 ? 'orange' : 'blue';
  }
  return (
    <Tag color={color} icon={<ClockCircleOutlined />} title={formatDateTime(due)}>
      {label}: {text}
    </Tag>
  );
}

export function TicketSla({ view }: { view: TicketView }) {
  const { t } = useTranslation(GOLIVE_NS);
  const tk = view.ticket;
  const closed = tk.resolvedAt ?? tk.closedAt;
  return (
    <Space size={4} wrap>
      <SlaClock label={t('tickets.firstResponse')} due={tk.firstResponseDueAt} reachedAt={tk.firstResponseAt} breached={view.firstResponseBreached} />
      <SlaClock label={t('tickets.resolution')} due={tk.resolutionDueAt} reachedAt={closed} breached={view.resolutionBreached} />
    </Space>
  );
}

/** US-SAAS-074: the tenant's support tickets, opened in the app with the tenant context; the SLA clock starts then. */
export function SupportTicketsPage() {
  const { t } = useTranslation(GOLIVE_NS);
  const [openOnly, setOpenOnly] = useState(false);
  const [creating, setCreating] = useState(false);
  const q = useTickets(openOnly);
  return (
    <div>
      <PageHeader
        title={t('tickets.title')}
        subTitle={t('tickets.subTitle')}
        extra={
          <PermissionGate anyOf={P.SUPPORT_TICKET_CREATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('tickets.create')}
            </Button>
          </PermissionGate>
        }
      />
      <Space style={{ marginBottom: 12 }}>
        <Switch checked={openOnly} onChange={setOpenOnly} aria-label={t('tickets.openOnly')} />
        <span>{t('tickets.openOnly')}</span>
      </Space>
      <DataTable<TicketView>
        rowKey={(v) => v.ticket.id}
        data={q.data ?? []}
        isLoading={q.isLoading}
        error={q.error}
        size="small"
        locale={{ emptyText: t('tickets.empty') }}
        columns={[
          {
            title: t('tickets.ticketNo'),
            key: 'no',
            render: (_: unknown, v) => (
              <Link to="/saas/support-tickets/$ticketId" params={{ ticketId: v.ticket.id }}>
                {v.ticket.ticketNo}
              </Link>
            ),
          },
          { title: t('tickets.subject'), key: 'subject', render: (_: unknown, v) => v.ticket.subject },
          { title: t('tickets.severity'), key: 'severity', render: (_: unknown, v) => <SeverityTag s={v.ticket.severity} /> },
          { title: t('tickets.module'), key: 'module', render: (_: unknown, v) => t(`ticketModule.${v.ticket.moduleCode}`, { defaultValue: v.ticket.moduleCode }) },
          { title: t('field.status'), key: 'status', render: (_: unknown, v) => <TicketStatus s={v.ticket.status} /> },
          { title: t('tickets.sla'), key: 'sla', render: (_: unknown, v) => <TicketSla view={v} /> },
          { title: t('field.createdAt'), key: 'createdAt', render: (_: unknown, v) => formatDateTime(v.ticket.createdAt) },
        ]}
      />
      {creating ? <CreateTicketDrawer onClose={() => setCreating(false)} /> : null}
    </div>
  );
}

function SeverityTag({ s }: { s: string }) {
  const { t } = useTranslation(GOLIVE_NS);
  return <Tag color={SEVERITY_COLOURS[s]}>{t(`severity.${s}`, { defaultValue: s })}</Tag>;
}

function TicketStatus({ s }: { s: string }) {
  const { t } = useTranslation(GOLIVE_NS);
  return <Tag color={STATUS_COLOURS[s] ?? 'default'}>{t(`ticketStatus.${s}`, { defaultValue: s })}</Tag>;
}

function CreateTicketDrawer({ onClose }: { onClose: () => void }) {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const [form] = Form.useForm<NewTicket>();
  const open = useOpenTicket();
  const fb = useFeedback();
  const navigate = useNavigate();
  const submit = async () => {
    let v: NewTicket;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const created = await open.mutateAsync({
        ...v,
        subject: v.subject.trim(),
        description: v.description.trim(),
        context: { page: window.location.pathname, browser: navigator.userAgent.slice(0, 200) },
      });
      fb.done(t('tickets.created', { no: created.ticket.ticketNo }));
      onClose();
      void navigate({ to: '/saas/support-tickets/$ticketId', params: { ticketId: created.ticket.id } });
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open title={t('tickets.create')} onClose={onClose} onSubmit={() => void submit()} submitting={open.isPending} error={open.error} submitLabel={t('tickets.send')}>
      <Form<NewTicket> form={form} layout="vertical" initialValues={{ severity: 'S3', moduleCode: 'core', locale: i18n.language.startsWith('en') ? 'en-US' : 'vi-VN' }}>
        <Form.Item name="severity" label={t('tickets.severity')} extra={t('tickets.severityHint')} rules={[{ required: true }]}>
          <Select options={SEVERITIES.map((s) => ({ value: s, label: t(`severity.${s}`) }))} />
        </Form.Item>
        <Form.Item name="moduleCode" label={t('tickets.module')} rules={[{ required: true }]}>
          <Select options={TICKET_MODULES.map((m) => ({ value: m, label: t(`ticketModule.${m}`) }))} />
        </Form.Item>
        <Form.Item name="subject" label={t('tickets.subject')} rules={[{ required: true, whitespace: true, message: t('tickets.subjectRequired') }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="description" label={t('tickets.description')} rules={[{ required: true, whitespace: true, message: t('tickets.descriptionRequired') }]}>
          <Input.TextArea rows={6} maxLength={10000} />
        </Form.Item>
        <Form.Item name="locale" label={t('tickets.locale')}>
          <Select
            options={[
              { value: 'vi-VN', label: t('settings.locale.vi-VN') },
              { value: 'en-US', label: t('settings.locale.en-US') },
            ]}
          />
        </Form.Item>
        <Typography.Text type="secondary">{t('tickets.contextHint')}</Typography.Text>
      </Form>
    </FormDrawer>
  );
}

/** The ticket with its SLA clock, the conversation and a reply box. */
export function SupportTicketPage({ ticketId }: { ticketId: UUID }) {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useTicket(ticketId);
  const back = [{ label: t('tickets.title'), to: '/saas/support-tickets' }];
  const v = q.data;
  if (q.error) {
    return (
      <div>
        <PageHeader title={t('tickets.title')} breadcrumb={back} />
        <ProblemAlert error={q.error} />
      </div>
    );
  }
  if (!v) return <DataTable data={[]} isLoading />;
  const tk = v.ticket;
  return (
    <div>
      <PageHeader breadcrumb={back} title={`${tk.ticketNo} · ${tk.subject}`} extra={<TicketStatus s={tk.status} />} />
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Card size="small">
          <Space direction="vertical" style={{ width: '100%' }}>
            <TicketSla view={v} />
            <DescriptionList
              size="small"
              column={{ xs: 1, md: 2 }}
              items={[
                { label: t('tickets.severity'), value: <SeverityTag s={tk.severity} /> },
                { label: t('tickets.module'), value: t(`ticketModule.${tk.moduleCode}`, { defaultValue: tk.moduleCode }) },
                { label: t('field.createdAt'), value: formatDateTime(tk.createdAt) },
                { label: t('tickets.firstResponseDue'), value: formatDateTime(tk.firstResponseDueAt) },
                { label: t('tickets.resolutionDue'), value: formatDateTime(tk.resolutionDueAt) },
                { label: t('tickets.reuseHint'), value: <Typography.Text copyable>{tk.ticketNo}</Typography.Text> },
              ]}
            />
            <Typography.Paragraph style={{ whiteSpace: 'pre-wrap', marginBottom: 0 }}>{tk.description}</Typography.Paragraph>
          </Space>
        </Card>
        <Card size="small" title={t('tickets.conversation')}>
          {v.events.length === 0 ? (
            <Typography.Text type="secondary">{t('tickets.noEvents')}</Typography.Text>
          ) : (
            <Timeline
              items={v.events.map((e) => ({
                key: e.id,
                color: e.actorType === 'OPERATOR' ? 'green' : 'blue',
                children: (
                  <div>
                    <Typography.Text strong>{t(`actor.${e.actorType}`, { defaultValue: e.actorType })}</Typography.Text>{' '}
                    <Typography.Text type="secondary">{formatDateTime(e.createdAt)}</Typography.Text>
                    {e.statusTo ? <div>{t('tickets.statusTo', { status: t(`ticketStatus.${e.statusTo}`, { defaultValue: e.statusTo }) })}</div> : null}
                    {e.body ? <div style={{ whiteSpace: 'pre-wrap' }}>{e.body}</div> : null}
                  </div>
                ),
              }))}
            />
          )}
          <CommentBox ticket={tk} />
        </Card>
      </Space>
    </div>
  );
}

function CommentBox({ ticket }: { ticket: Ticket }) {
  const { t } = useTranslation(GOLIVE_NS);
  const [body, setBody] = useState('');
  const comment = useCommentTicket(ticket.id);
  const fb = useFeedback();
  if (ticket.status === 'CLOSED') return <Alert type="info" showIcon message={t('tickets.closed')} />;
  const send = async () => {
    try {
      await comment.mutateAsync(body.trim());
      setBody('');
      fb.done(t('tickets.commented'));
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <PermissionGate anyOf={P.SUPPORT_TICKET_CREATE}>
      <Space.Compact style={{ width: '100%', marginTop: 12 }}>
        <Input.TextArea aria-label={t('tickets.reply')} placeholder={t('tickets.reply')} rows={2} value={body} onChange={(e) => setBody(e.target.value)} maxLength={10000} />
        <Button type="primary" icon={<SendOutlined />} disabled={!body.trim()} loading={comment.isPending} onClick={() => void send()}>
          {t('tickets.send')}
        </Button>
      </Space.Compact>
    </PermissionGate>
  );
}
