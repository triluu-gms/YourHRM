import { useRef, useState } from 'react';
import { Alert, Button, Card, Space, Table, Tag, Typography } from 'antd';
import { LoginOutlined, LogoutOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { ProblemAlert, PageHeader } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { isOnline, useOnline } from '@/shared/pwa';
import type { CheckInResult, CheckInView } from './api';
import { useCheckInOptions, useWebCheckIn } from './queries';
import { CAPTURE_NS } from './i18n';

export const outcomeColor = (o: string) => (o === 'ACCEPTED' ? 'green' : o === 'REVIEW' ? 'orange' : 'red');

/** A client reference that stays the same while the employee retries the same press (BR-ATT-024 idempotency). */
const newRef = () => `web-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;

/**
 * ESS web check-in (BR-ATT-024, NFR-ATT-011): two buttons and today's check-ins. A failed send keeps its client
 * reference, so pressing again after a network error never records the punch twice; a successful answer starts a new
 * reference. The web never sends a location. Online only (SAAS-P2C-12, BR-SAAS-078 deferred to native): while the
 * browser is offline the buttons are disabled and a press is never queued for later; the server time is the punch time.
 */
export function MyCheckInPage() {
  const { t } = useTranslation(CAPTURE_NS);
  const options = useCheckInOptions();
  const checkIn = useWebCheckIn();
  const pending = useRef<{ ref: string; direction: 'IN' | 'OUT' } | null>(null);
  const [last, setLast] = useState<CheckInResult | null>(null);
  const online = useOnline();

  const reasons = (r: string[]) => r.map((x) => t(`reason.${x}`, { defaultValue: x })).join(', ');

  const press = async (direction: 'IN' | 'OUT') => {
    if (!isOnline()) return; // online-only: nothing is stored to be sent later
    if (!pending.current || pending.current.direction !== direction) {
      pending.current = { ref: newRef(), direction };
    }
    try {
      const r = await checkIn.mutateAsync({ clientRef: pending.current.ref, direction });
      pending.current = null;
      setLast(r);
    } catch {
      // the reference is kept for the retry; the error is shown below
    }
  };

  const o = options.data;
  const blocked = o ? (!o.webEnabled ? t('me.disabled') : !o.webAllowed ? t('me.notAllowed') : null) : null;

  return (
    <div>
      <PageHeader title={t('me.title')} subTitle={t('me.subtitle')} />
      {options.error ? <ProblemAlert error={options.error} style={{ marginBottom: 12 }} /> : null}
      {blocked ? <Alert type="info" showIcon message={blocked} style={{ marginBottom: 12 }} /> : null}
      {!online ? <Alert type="warning" showIcon role="alert" message={t('me.offline')} style={{ marginBottom: 12 }} /> : null}

      <Card style={{ marginBottom: 16 }}>
        <Space size="large" wrap>
          <Button
            type="primary"
            size="large"
            icon={<LoginOutlined />}
            disabled={!o || !!blocked || !online}
            loading={checkIn.isPending && checkIn.variables?.direction === 'IN'}
            onClick={() => void press('IN')}
          >
            {t('me.checkIn')}
          </Button>
          <Button
            size="large"
            icon={<LogoutOutlined />}
            disabled={!o || !!blocked || !online}
            loading={checkIn.isPending && checkIn.variables?.direction === 'OUT'}
            onClick={() => void press('OUT')}
          >
            {t('me.checkOut')}
          </Button>
        </Space>
        {checkIn.error ? (
          <Alert type="error" showIcon style={{ marginTop: 12 }} message={t('me.noNetwork')} description={<ProblemAlert error={checkIn.error} />} />
        ) : null}
        {last && !checkIn.error ? (
          <Alert
            style={{ marginTop: 12 }}
            showIcon
            type={last.outcome === 'ACCEPTED' ? 'success' : last.outcome === 'REVIEW' ? 'warning' : 'error'}
            message={
              last.outcome === 'ACCEPTED'
                ? t('me.done', { time: last.punchAt ? formatDateTime(last.punchAt) : '' })
                : last.outcome === 'REVIEW'
                  ? t('me.held', { reasons: reasons(last.reasons) })
                  : t('me.rejected', { reasons: reasons(last.reasons) })
            }
          />
        ) : null}
      </Card>

      <Typography.Title level={5}>{t('me.today')}</Typography.Title>
      <Table<CheckInView>
        rowKey="id"
        size="small"
        pagination={false}
        loading={options.isLoading}
        dataSource={o?.today ?? []}
        locale={{ emptyText: t('me.empty') }}
        columns={[
          { title: t('me.time'), dataIndex: 'capturedAt', render: (v: string) => formatDateTime(v) },
          { title: t('me.channel'), dataIndex: 'channel', render: (v: string) => t(`channel.${v}`) },
          { title: t('me.direction'), dataIndex: 'direction', render: (v: string) => t(`direction.${v}`) },
          {
            title: t('me.outcome'),
            key: 'outcome',
            render: (_, c) => (
              <Tag color={outcomeColor(c.outcome)}>{c.reviewStatus ? t(`review.${c.reviewStatus}`) : t(`outcome.${c.outcome}`)}</Tag>
            ),
          },
          { title: t('me.reasons'), dataIndex: 'reasons', render: (v: string[]) => reasons(v) },
        ]}
      />
    </div>
  );
}
