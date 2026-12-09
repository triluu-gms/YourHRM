import { useState } from 'react';
import { Button, Card, Form, InputNumber, Select, Space, Tag, Tooltip, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { DataTable } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import { RINGS, type QuotaView, type ToggleView } from '../api';
import { useQuotas, useSetQuota, useSetRing, useToggles } from '../queries';
import { PlatformRoleGate } from '../session';
import { ConsoleProblem, ConsoleRoles, ReasonModal, num, useConsoleFeedback, useTarget } from '../common';

/**
 * Release ring, calculation toggles (US-SAAS-072) and quotas (US-SAAS-075) of one tenant, PLATFORM_OPS. Every change
 * needs a reason and is audited; a quota set to its default goes back to the pool share.
 */
export function TenantOpsPanel({ tenantId }: { tenantId: string }) {
  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <RingCard tenantId={tenantId} />
      <QuotaCard tenantId={tenantId} />
    </Space>
  );
}

function RingCard({ tenantId }: { tenantId: string }) {
  const { t, i18n } = useTranslation(CONSOLE_NS);
  const en = i18n.language.startsWith('en');
  const q = useToggles(tenantId);
  const setRing = useSetRing(tenantId);
  const feedback = useConsoleFeedback();
  const [ring, setRingValue] = useState<string | undefined>();
  const [open, setOpen] = useState(false);
  const current = q.data?.ring;

  const submit = async (reason: string) => {
    if (!ring) return;
    try {
      await setRing.mutateAsync({ ring, reason });
      feedback.done(t('ops.ringSaved', { ring: t(`ring.${ring}`) }));
      setOpen(false);
      setRingValue(undefined);
    } catch {
      // shown in the modal
    }
  };

  return (
    <Card size="small" title={t('ops.ringTitle')}>
      <ConsoleProblem error={q.error} style={{ marginBottom: 12 }} />
      <Space wrap style={{ marginBottom: 12 }}>
        <span>{t('ops.currentRing')}</span>
        {current ? <Tag color="purple">{t(`ring.${current}`, { defaultValue: current })}</Tag> : null}
        {q.data?.ringReason ? <Typography.Text type="secondary">{q.data.ringReason}</Typography.Text> : null}
        <PlatformRoleGate anyOf={ConsoleRoles.OPS}>
          <Select
            aria-label={t('ops.newRing')}
            placeholder={t('ops.newRing')}
            style={{ width: 180 }}
            value={ring}
            onChange={setRingValue}
            options={RINGS.filter((r) => r !== current).map((r) => ({ value: r, label: t(`ring.${r}`) }))}
          />
          <Button type="primary" disabled={!ring} onClick={() => setOpen(true)}>
            {t('ops.assignRing')}
          </Button>
        </PlatformRoleGate>
      </Space>
      <DataTable<ToggleView>
        rowKey="key"
        data={q.data?.toggles}
        isLoading={q.isLoading}
        columns={[
          {
            title: t('ops.toggle'),
            dataIndex: 'key',
            render: (k: string, r) => (
              <div>
                <Typography.Text code>{k}</Typography.Text>
                <div style={{ fontSize: 12 }}>{(en ? r.descriptionEn : r.descriptionVi) || r.descriptionVi || r.descriptionEn}</div>
              </div>
            ),
          },
          { title: t('field.module'), dataIndex: 'module', render: (m?: string | null) => (m ? t(`module.${m}`, { defaultValue: m }) : '—') },
          {
            title: t('ops.rings'),
            dataIndex: 'rings',
            render: (rings: string[]) => rings.map((r) => <Tag key={r}>{t(`ring.${r}`, { defaultValue: r })}</Tag>),
          },
          { title: t('ops.effectiveFrom'), dataIndex: 'effectiveFrom', render: (d?: string | null) => formatDate(d) },
          {
            title: t('ops.optIn'),
            key: 'optIn',
            render: (_: unknown, r) => (r.optInAllowed ? (r.optedIn ? t('ops.optedIn') : t('ops.optInAllowed')) : '—'),
          },
          {
            title: t('ops.on'),
            key: 'on',
            render: (_: unknown, r) => (
              <Tooltip title={t(`toggleReason.${r.reason}`, { defaultValue: r.reason })}>
                <Tag color={r.on ? 'green' : 'default'}>{r.on ? t('ops.toggleOn') : t('ops.toggleOff')}</Tag>
              </Tooltip>
            ),
          },
        ]}
      />
      <ReasonModal
        open={open}
        title={ring ? t('ops.confirmRing', { ring: t(`ring.${ring}`) }) : ''}
        onCancel={() => {
          setOpen(false);
          setRing.reset();
        }}
        onSubmit={(r) => void submit(r)}
        submitting={setRing.isPending}
        error={setRing.error}
      />
    </Card>
  );
}

function QuotaCard({ tenantId }: { tenantId: string }) {
  const { t } = useTranslation(CONSOLE_NS);
  const q = useQuotas(tenantId);
  const save = useSetQuota(tenantId);
  const feedback = useConsoleFeedback();
  const editing = useTarget<{ quota: QuotaView; reset: boolean }>();
  const [limit, setLimit] = useState<number | null>(null);

  const submit = async (reason: string) => {
    if (!editing.target) return;
    const { quota, reset } = editing.target;
    try {
      await save.mutateAsync({ key: quota.key, limit: reset ? null : limit, reason });
      feedback.done(t('ops.quotaSaved'));
      editing.close();
    } catch {
      // shown in the modal
    }
  };

  return (
    <Card size="small" title={t('ops.quotaTitle')}>
      <DataTable<QuotaView>
        rowKey="key"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('ops.quota'), dataIndex: 'key', render: (k: string) => <span title={k}>{t(`quota.${k}`, { defaultValue: k })}</span> },
          { title: t('ops.limit'), dataIndex: 'limit', align: 'right', render: (v: number) => <strong>{num(v)}</strong> },
          { title: t('ops.defaultLimit'), dataIndex: 'defaultLimit', align: 'right', render: (v: number) => num(v) },
          { title: t('ops.pool'), dataIndex: 'poolCapacity', align: 'right', render: (v: number) => num(v) },
          {
            title: t('field.source'),
            dataIndex: 'source',
            render: (s: string) => <Tag color={s === 'OPERATOR' ? 'purple' : 'default'}>{t(`quotaSource.${s}`, { defaultValue: s })}</Tag>,
          },
          {
            title: t('field.reason'),
            dataIndex: 'reason',
            render: (r: string | null | undefined, row) => (r ? <span title={formatDateTime(row.updatedAt)}>{r}</span> : '—'),
          },
          {
            key: 'actions',
            render: (_: unknown, row) => (
              <PlatformRoleGate anyOf={ConsoleRoles.OPS}>
                <Space>
                  <Button
                    size="small"
                    onClick={() => {
                      setLimit(row.limit);
                      editing.open({ quota: row, reset: false });
                    }}
                  >
                    {t('action.edit')}
                  </Button>
                  {row.source === 'OPERATOR' ? (
                    <Button size="small" onClick={() => editing.open({ quota: row, reset: true })}>
                      {t('ops.resetQuota')}
                    </Button>
                  ) : null}
                </Space>
              </PlatformRoleGate>
            ),
          },
        ]}
      />
      <ReasonModal
        open={!!editing.target}
        title={
          editing.target
            ? editing.target.reset
              ? t('ops.resetQuotaTitle', { quota: t(`quota.${editing.target.quota.key}`, { defaultValue: editing.target.quota.key }) })
              : t('ops.editQuotaTitle', { quota: t(`quota.${editing.target.quota.key}`, { defaultValue: editing.target.quota.key }) })
            : ''
        }
        onCancel={() => {
          editing.close();
          save.reset();
        }}
        onSubmit={(r) => void submit(r)}
        submitting={save.isPending}
        error={save.error}
      >
        {editing.target && !editing.target.reset ? (
          <Form layout="vertical">
            <Form.Item label={t('ops.limit')} extra={t('ops.limitHint', { pool: editing.target.quota.poolCapacity })}>
              <InputNumber
                aria-label={t('ops.limit')}
                min={1}
                precision={0}
                value={limit}
                onChange={(v) => setLimit(v)}
                style={{ width: 200 }}
              />
            </Form.Item>
          </Form>
        ) : null}
      </ReasonModal>
    </Card>
  );
}
