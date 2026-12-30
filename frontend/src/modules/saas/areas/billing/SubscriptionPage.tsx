import { useState } from 'react';
import { Alert, Button, Card, Col, Form, Input, InputNumber, List, Modal, Row, Select, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatMoney } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import type { PlanOption, Preview } from './api';
import { OverdueBanner, TrialBanner } from './Banners';
import { useChangePlan, usePreview, useRedeem, useSubscription } from './queries';
import { BILLING_NS } from './i18n';

const CYCLES = ['MONTHLY', 'QUARTERLY', 'ANNUAL'];

/**
 * The Tenant Owner's subscription (BR-SAAS-011): current plan, the other plans with a priced preview before the
 * change (upgrade now; downgrade at the period end; MIXED adds now and removes at the period end) and promotion codes.
 */
export function SubscriptionPage() {
  const { t, i18n } = useTranslation(BILLING_NS);
  const q = useSubscription();
  const canEdit = usePermission(P.BILLING_UPDATE);
  const [target, setTarget] = useState<PlanOption | null>(null);
  const s = q.data;
  const name = (p: PlanOption) => (i18n.language.startsWith('en') ? p.nameEn : p.nameVi);
  return (
    <div>
      <PageHeader title={t('subscription.title')} subTitle={t('subscription.subTitle')} />
      <OverdueBanner />
      <TrialBanner canEdit={canEdit} />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {s?.current ? (
        <Card size="small" title={t('subscription.current')} style={{ marginBottom: 16 }} loading={q.isLoading}>
          <DescriptionList
            column={3}
            size="small"
            items={[
              { label: t('field.plan'), value: `${s.current.planCode} v${s.current.planVersion}` },
              { label: t('field.cycle'), value: t(`cycle.${s.current.billingCycle}`, { defaultValue: s.current.billingCycle }) },
              { label: t('field.seats'), value: s.current.committedSeats },
              { label: t('field.startDate'), value: formatDate(s.current.startDate) },
              { label: t('field.endDate'), value: formatDate(s.current.endDate) },
              { label: t('field.status'), value: t(`subStatus.${s.current.status}`, { defaultValue: s.current.status }) },
            ]}
          />
          {s.scheduled ? (
            <Alert
              type="info"
              showIcon
              style={{ marginTop: 12 }}
              message={t('subscription.scheduled', { plan: `${s.scheduled.planCode} v${s.scheduled.planVersion}`, date: formatDate(s.scheduled.startDate) })}
            />
          ) : null}
        </Card>
      ) : null}
      <Typography.Title level={5}>{t('subscription.plans')}</Typography.Title>
      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        {(s?.plans ?? []).map((p) => (
          <Col key={p.planVersionId} xs={24} md={12} xl={8}>
            <Card
              size="small"
              title={name(p)}
              extra={p.current ? <Tag color="green">{t('subscription.yourPlan')}</Tag> : null}
              actions={
                canEdit
                  ? [
                      <Button key="choose" type="link" onClick={() => setTarget(p)}>
                        {p.current ? t('subscription.changeCycle') : t('subscription.choose')}
                      </Button>,
                    ]
                  : undefined
              }
            >
              <Typography.Paragraph style={{ marginBottom: 4 }}>
                {t('field.modules')}: {p.modules.join(', ')}
              </Typography.Paragraph>
              {p.supportLevel ? <Typography.Text type="secondary">{t('field.support')}: {p.supportLevel}</Typography.Text> : null}
            </Card>
          </Col>
        ))}
      </Row>
      <Promotions canEdit={canEdit} />
      {target && s ? (
        <ChangeModal
          plan={target}
          planName={name(target)}
          initialCycle={s.current?.billingCycle ?? 'MONTHLY'}
          initialSeats={s.current?.committedSeats ?? null}
          onClose={() => setTarget(null)}
        />
      ) : null}
    </div>
  );
}

function Promotions({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation(BILLING_NS);
  const q = useSubscription();
  const redeem = useRedeem();
  const fb = useFeedback();
  const [code, setCode] = useState('');
  const submit = async () => {
    try {
      await redeem.mutateAsync(code.trim().toUpperCase());
      fb.saved();
      setCode('');
    } catch {
      // shown below
    }
  };
  return (
    <Card size="small" title={t('promo.title')}>
      <List
        size="small"
        locale={{ emptyText: t('promo.none') }}
        dataSource={q.data?.promotions ?? []}
        renderItem={(r) => (
          <List.Item>
            <Space>
              <Tag>{r.code}</Tag>
              {t(`discount.${r.discountType}`, { value: r.discountValue, defaultValue: `${r.discountType} ${r.discountValue}` })}
              <Typography.Text type="secondary">
                {formatDate(r.validFrom)} – {formatDate(r.validTo) || '…'}
              </Typography.Text>
              {!r.stackable ? <Tag color="orange">{t('promo.notStackable')}</Tag> : null}
            </Space>
          </List.Item>
        )}
      />
      {canEdit ? (
        <Space.Compact style={{ marginTop: 12, maxWidth: 360 }}>
          <Input aria-label={t('promo.code')} placeholder={t('promo.code')} value={code} onChange={(e) => setCode(e.target.value)} maxLength={40} />
          <Button type="primary" disabled={!code.trim()} loading={redeem.isPending} onClick={() => void submit()}>
            {t('promo.apply')}
          </Button>
        </Space.Compact>
      ) : null}
      {redeem.error ? <ProblemAlert error={redeem.error} style={{ marginTop: 12 }} /> : null}
    </Card>
  );
}

interface ChangeForm {
  billingCycle: string;
  committedSeats?: number | null;
}

function ChangeModal({
  plan,
  planName,
  initialCycle,
  initialSeats,
  onClose,
}: {
  plan: PlanOption;
  planName: string;
  initialCycle: string;
  initialSeats: number | null;
  onClose: () => void;
}) {
  const { t } = useTranslation(BILLING_NS);
  const [form] = Form.useForm<ChangeForm>();
  const preview = usePreview();
  const change = useChangePlan();
  const fb = useFeedback();
  const body = (v: ChangeForm) => ({ planVersionId: plan.planVersionId, billingCycle: v.billingCycle, committedSeats: v.committedSeats ?? null });
  const runPreview = async () => {
    const v = await form.validateFields().catch(() => null);
    if (v) preview.mutate(body(v));
  };
  const confirm = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await change.mutateAsync(body(v));
      fb.saved();
      onClose();
    } catch {
      // shown in the modal
    }
  };
  const p = preview.data;
  return (
    <Modal
      open
      width={720}
      title={t('change.title', { plan: planName })}
      onCancel={onClose}
      destroyOnHidden
      footer={
        <Space>
          <Button onClick={onClose}>{t('action.cancel')}</Button>
          <Button onClick={() => void runPreview()} loading={preview.isPending}>
            {t('change.preview')}
          </Button>
          <Button type="primary" disabled={!p} loading={change.isPending} onClick={() => void confirm()}>
            {t('change.confirm')}
          </Button>
        </Space>
      }
    >
      <Form<ChangeForm> form={form} layout="inline" initialValues={{ billingCycle: initialCycle, committedSeats: initialSeats }} onValuesChange={() => preview.reset()}>
        <Form.Item name="billingCycle" label={t('field.cycle')}>
          <Select style={{ width: 160 }} options={CYCLES.map((c) => ({ value: c, label: t(`cycle.${c}`) }))} />
        </Form.Item>
        <Form.Item name="committedSeats" label={t('field.seats')}>
          <InputNumber min={1} />
        </Form.Item>
      </Form>
      {preview.error ? <ProblemAlert error={preview.error} style={{ marginTop: 12 }} /> : null}
      {change.error ? <ProblemAlert error={change.error} style={{ marginTop: 12 }} /> : null}
      {p ? <PreviewView preview={p} /> : null}
    </Modal>
  );
}

/** `module.pay` / `limit.employees` / a feature key, as `PlanChangeService.reductions`. */
export function reductionKey(r: string): { key: string; item: string } {
  if (r.startsWith('module.')) return { key: 'reduction.module', item: r.substring(7) };
  if (r.startsWith('limit.')) return { key: 'reduction.limit', item: r.substring(6) };
  return { key: 'reduction.feature', item: r };
}

/** The priced preview of a plan change, with what is removed and when. */
export function PreviewView({ preview: p }: { preview: Preview }) {
  const { t } = useTranslation(BILLING_NS);
  const diff = Number(p.proratedDifference ?? 0);
  return (
    <div style={{ marginTop: 16 }}>
      <Alert
        type={p.reductions.length ? 'warning' : 'success'}
        showIcon
        message={t(`mode.${p.mode}`, { date: formatDate(p.effectiveDate), defaultValue: p.mode })}
        description={
          p.reductions.length ? (
            <>
              {t('change.reductions', { date: formatDate(p.reductionsEffectiveDate ?? p.effectiveDate) })}
              <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
                {p.reductions.map((r) => (
                  <li key={r}>{t(reductionKey(r).key, { item: reductionKey(r).item })}</li>
                ))}
              </ul>
            </>
          ) : null
        }
      />
      <DescriptionList
        style={{ marginTop: 12 }}
        column={2}
        size="small"
        items={[
          { label: t('change.monthlyBefore'), value: formatMoney(p.monthlyBefore ?? null) },
          { label: t('change.monthlyAfter'), value: formatMoney(p.monthlyAfter ?? null) },
          { label: t('change.prorated'), value: diff === 0 ? '0' : `${diff > 0 ? '+' : ''}${formatMoney(diff)}` },
          { label: t('change.effectiveDate'), value: formatDate(p.effectiveDate) },
        ]}
      />
    </div>
  );
}
