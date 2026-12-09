import { Link } from '@tanstack/react-router';
import { Alert, Badge, Button, Card, Empty, List, Space, Tag, Tooltip, Typography } from 'antd';
import { CheckOutlined, NotificationOutlined, WarningOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useMeOptional, hasPermission } from '@/shared/auth';
import { PageHeader, ProblemAlert } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { pick } from './api';
import { opsApi, type Notice } from './opsApi';
import { useNotices } from './queries';
import { GOLIVE_NS } from './i18n';

const ACK_KEY = ['saas', 'ops', 'notices', 'acknowledged'] as const;

/**
 * The notices I acknowledged (`GET /saas/notices/acknowledged`, kept per user on the server, so a dismissed banner
 * stays dismissed on every device). Shared by the banner, the list and the header bell through the query cache.
 */
function useAcknowledged() {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ACK_KEY, queryFn: opsApi.acknowledgedNotices, staleTime: 5 * 60_000 });
  const m = useMutation({
    mutationFn: (id: string) => opsApi.acknowledgeNotice(id),
    onSuccess: (ids) => qc.setQueryData(ACK_KEY, ids),
  });
  return { ids: q.data ?? [], ack: (id: string) => m.mutate(id) };
}

/** A maintenance window that has not ended yet. */
export const isUpcomingMaintenance = (n: Notice, now = Date.now()) =>
  n.kind === 'MAINTENANCE' && (!n.endsAt || new Date(n.endsAt).getTime() > now);

function windowText(n: Notice) {
  return n.startsAt ? `${formatDateTime(n.startsAt)}${n.endsAt ? ` – ${formatDateTime(n.endsAt)}` : ''}` : '';
}

function Warnings({ n }: { n: Notice }) {
  const { t } = useTranslation(GOLIVE_NS);
  if (!n.warnings?.length) return null;
  return (
    <Space size={4} wrap>
      {n.warnings.map((w) => (
        <Tag key={w} color="orange" icon={<WarningOutlined />}>
          {t(`noticeWarning.${w}`, { defaultValue: w })}
        </Tag>
      ))}
    </Space>
  );
}

/** The maintenance banner: every upcoming window the user has not acknowledged yet. */
export function NoticeBanner() {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const q = useNotices();
  const { ids, ack } = useAcknowledged();
  const pending = (q.data ?? []).filter((n) => isUpcomingMaintenance(n) && !ids.includes(n.id));
  if (pending.length === 0) return null;
  return (
    <Space direction="vertical" style={{ width: '100%', marginBottom: 12 }}>
      {pending.map((n) => (
        <Alert
          key={n.id}
          type={n.warnings?.length ? 'warning' : 'info'}
          showIcon
          message={`${pick(i18n.language, n.titleVi, n.titleEn)} · ${windowText(n)}`}
          description={
            <Space direction="vertical" size={4}>
              {pick(i18n.language, n.bodyVi, n.bodyEn) || null}
              <Warnings n={n} />
            </Space>
          }
          action={
            <Button size="small" icon={<CheckOutlined />} onClick={() => ack(n.id)}>
              {t('notices.acknowledge')}
            </Button>
          }
        />
      ))}
    </Space>
  );
}

/** Header widget: a bell that counts unacknowledged maintenance windows and opens the notices page. */
export function NoticeHeaderWidget() {
  const { t } = useTranslation(GOLIVE_NS);
  const me = useMeOptional();
  const allowed = hasPermission(me.data, P.RELEASE_NOTICE_VIEW);
  const q = useNotices();
  const { ids } = useAcknowledged();
  if (!allowed) return null;
  const count = (q.data ?? []).filter((n) => isUpcomingMaintenance(n) && !ids.includes(n.id)).length;
  return (
    <Tooltip title={t('notices.title')}>
      <Link to="/saas/notices" aria-label={t('notices.title')}>
        <Badge count={count} size="small">
          <NotificationOutlined style={{ fontSize: 18 }} />
        </Badge>
      </Link>
    </Tooltip>
  );
}

/** US-SAAS-073: release notes and maintenance notices, with the maintenance warnings and their acknowledgement. */
export function NoticesPage() {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const q = useNotices();
  const { ids, ack } = useAcknowledged();
  const notices = [...(q.data ?? [])].sort((a, b) => (b.startsAt ?? b.publishedAt ?? b.createdAt).localeCompare(a.startsAt ?? a.publishedAt ?? a.createdAt));
  return (
    <div>
      <PageHeader title={t('notices.title')} subTitle={t('notices.subTitle')} />
      <NoticeBanner />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      <Card size="small">
        <List<Notice>
          loading={q.isLoading}
          dataSource={notices}
          locale={{ emptyText: <Empty description={t('notices.empty')} /> }}
          renderItem={(n) => {
            const done = ids.includes(n.id);
            return (
              <List.Item
                actions={
                  isUpcomingMaintenance(n)
                    ? [
                        done ? (
                          <Tag key="ack" color="green" icon={<CheckOutlined />}>
                            {t('notices.acknowledged')}
                          </Tag>
                        ) : (
                          <Button key="ack" size="small" onClick={() => ack(n.id)}>
                            {t('notices.acknowledge')}
                          </Button>
                        ),
                      ]
                    : []
                }
              >
                <List.Item.Meta
                  title={
                    <Space wrap>
                      <Tag color={n.kind === 'MAINTENANCE' ? 'orange' : 'blue'}>{t(`noticeKind.${n.kind}`, { defaultValue: n.kind })}</Tag>
                      {n.versionLabel ? <Tag>{n.versionLabel}</Tag> : null}
                      <span>{pick(i18n.language, n.titleVi, n.titleEn)}</span>
                    </Space>
                  }
                  description={
                    <Space direction="vertical" size={4}>
                      {n.startsAt ? <Typography.Text type="secondary">{windowText(n)}</Typography.Text> : null}
                      <Typography.Paragraph style={{ whiteSpace: 'pre-wrap', marginBottom: 0 }}>{pick(i18n.language, n.bodyVi, n.bodyEn)}</Typography.Paragraph>
                      <Warnings n={n} />
                      {n.shortNoticeReason ? <Typography.Text type="secondary">{t('notices.shortNotice', { reason: n.shortNoticeReason })}</Typography.Text> : null}
                    </Space>
                  }
                />
              </List.Item>
            );
          }}
        />
      </Card>
    </div>
  );
}
