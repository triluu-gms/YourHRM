import { useState } from 'react';
import { Button, Checkbox, DatePicker, Form, Input, InputNumber, Modal, Select, Space, Switch, Tag, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, PageHeader } from '@/shared/components';
import { ConsoleProblem, ReasonModal, TenantPicker, useConsoleFeedback, useTarget } from '../console/common';
import { FLAG_MODULES, RINGS, type FlagView } from './api';
import { GOV_NS } from './i18n';
import { useFlags, useKillFlag, useRemoveFlagTarget, useResetFlag, useSaveFlag, useSetFlagTarget } from './queries';

interface FlagForm {
  key: string;
  module: string;
  descriptionVi: string;
  descriptionEn: string;
  enabledGlobally: boolean;
  rings: string[];
  plans: string[];
  effectiveFrom?: Dayjs | null;
  optIn: boolean;
  rolloutPercent: number;
  archived: boolean;
  reason: string;
}

interface RuleForm {
  tenantId: UUID;
  enabled: boolean;
  userGroups: string[];
  reason: string;
}

/**
 * Feature flags and kill-switches (BR-SAAS-009): scopes global / plan / ring / announced date / percentage, tenant and
 * user-group rules, and the kill-switch (off everywhere within 60 s). Route guard: PLATFORM_OPS.
 */
export function FeatureFlagsPage() {
  const { t, i18n } = useTranslation(GOV_NS);
  const q = useFlags();
  const save = useSaveFlag();
  const kill = useKillFlag();
  const setRule = useSetFlagTarget();
  const removeRule = useRemoveFlagTarget();
  const fb = useConsoleFeedback();
  const [editing, setEditing] = useState<FlagView | 'new' | null>(null);
  const [ruleFor, setRuleFor] = useState<FlagView | null>(null);
  const killTarget = useTarget<FlagView>();
  const resetTarget = useTarget<FlagView>();
  const reset = useResetFlag();
  const [form] = Form.useForm<FlagForm>();
  const [ruleForm] = Form.useForm<RuleForm>();
  const english = i18n.language.startsWith('en');

  const openEdit = (f: FlagView | 'new') => {
    setEditing(f);
    form.setFieldsValue(
      f === 'new'
        ? { key: '', module: 'pay', descriptionVi: '', descriptionEn: '', enabledGlobally: false, rings: [], plans: [], effectiveFrom: null, optIn: false, rolloutPercent: 0, archived: false, reason: '' }
        : { ...f, effectiveFrom: f.effectiveFrom ? dayjs(f.effectiveFrom) : null, archived: f.status === 'ARCHIVED', reason: '' },
    );
  };

  const submitEdit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v || !editing) return;
    try {
      await save.mutateAsync({
        key: v.key.trim(),
        module: v.module,
        descriptionVi: v.descriptionVi,
        descriptionEn: v.descriptionEn,
        enabledGlobally: v.enabledGlobally,
        rings: v.rings,
        plans: v.plans,
        effectiveFrom: v.effectiveFrom ? v.effectiveFrom.format('YYYY-MM-DD') : null,
        optIn: v.optIn,
        rolloutPercent: v.rolloutPercent,
        status: v.archived ? 'ARCHIVED' : 'ACTIVE',
        version: editing === 'new' ? null : (editing.version ?? null),
        reason: v.reason.trim(),
      });
      fb.done(t('flags.saved'));
      setEditing(null);
    } catch {
      // shown in the modal
    }
  };

  const submitRule = async () => {
    const v = await ruleForm.validateFields().catch(() => null);
    if (!v || !ruleFor) return;
    try {
      await setRule.mutateAsync({ key: ruleFor.key, tenantId: v.tenantId, body: { enabled: v.enabled, userGroups: v.enabled ? v.userGroups ?? [] : [], reason: v.reason.trim() } });
      fb.done(t('flags.ruleSaved'));
      setRuleFor(null);
    } catch {
      // shown in the modal
    }
  };

  const scopes = (f: FlagView) => (
    <Space size={[4, 4]} wrap>
      {f.enabledGlobally ? <Tag color="green">{t('flags.global')}</Tag> : null}
      {f.rings.map((r) => (
        <Tag key={r}>{t(`ring.${r}`)}</Tag>
      ))}
      {f.plans.map((p) => (
        <Tag key={p} color="purple">
          {p}
        </Tag>
      ))}
      {f.effectiveFrom ? <Tag color="blue">{t('flags.from', { date: dayjs(f.effectiveFrom).format('DD/MM/YYYY') })}</Tag> : null}
      {f.rolloutPercent > 0 ? <Tag color="gold">{t('flags.percent', { pct: f.rolloutPercent })}</Tag> : null}
      {f.optIn ? <Tag>{t('flags.optIn')}</Tag> : null}
      {f.targets.length > 0 ? <Tag color="cyan">{t('flags.tenantRules', { count: f.targets.length })}</Tag> : null}
    </Space>
  );

  return (
    <div>
      <PageHeader
        title={t('flags.title')}
        subTitle={t('flags.subTitle')}
        extra={
          <Button type="primary" onClick={() => openEdit('new')}>
            {t('flags.new')}
          </Button>
        }
      />
      <DataTable<FlagView>
        rowKey="key"
        data={q.data ?? []}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          {
            title: t('flags.flag'),
            dataIndex: 'key',
            render: (k: string, f) => (
              <Space direction="vertical" size={0}>
                <span>{english ? f.descriptionEn : f.descriptionVi}</span>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  <code>{k}</code> · {f.module} · {t(`flags.source.${f.source}`)}
                  {f.status === 'ARCHIVED' ? ` · ${t('flags.archived')}` : ''}
                </Typography.Text>
                {f.overridesConfig ? <Tag color="orange">{t('flags.overridesConfig')}</Tag> : null}
                {Object.keys(f.unmatchedGroups ?? {}).length > 0 ? (
                  <Tag color="red">{t('flags.unmatchedGroups', { count: Object.keys(f.unmatchedGroups ?? {}).length })}</Tag>
                ) : null}
              </Space>
            ),
          },
          { title: t('flags.scopes'), key: 'scopes', render: (_: unknown, f) => scopes(f) },
          {
            title: t('flags.killSwitch'),
            dataIndex: 'killed',
            render: (killed: boolean, f) =>
              killed ? (
                <Space direction="vertical" size={0}>
                  <Tag color="red">{t('flags.killed')}</Tag>
                  <Typography.Text type="secondary">{f.killReason}</Typography.Text>
                </Space>
              ) : (
                <Tag color="green">{t('flags.live')}</Tag>
              ),
          },
          {
            title: t('flags.actions'),
            key: 'actions',
            render: (_: unknown, f) => (
              <Space>
                <Button size="small" onClick={() => openEdit(f)}>
                  {t('flags.edit')}
                </Button>
                <Button
                  size="small"
                  onClick={() => {
                    setRuleFor(f);
                    ruleForm.setFieldsValue({ enabled: true, userGroups: [], reason: '' });
                  }}
                >
                  {t('flags.addRule')}
                </Button>
                {f.overridesConfig ? (
                  <Button size="small" onClick={() => resetTarget.open(f)}>
                    {t('flags.resetToConfig')}
                  </Button>
                ) : null}
                <Button size="small" danger={!f.killed} onClick={() => killTarget.open(f)}>
                  {f.killed ? t('flags.release') : t('flags.kill')}
                </Button>
              </Space>
            ),
          },
        ]}
        expandable={{
          rowExpandable: (f) => f.targets.length > 0,
          expandedRowRender: (f) => (
            <DataTable
              rowKey="tenantId"
              data={f.targets}
              columns={[
                { title: t('flags.tenant'), dataIndex: 'tenantId' },
                {
                  title: t('flags.rule'),
                  key: 'rule',
                  render: (_: unknown, r: FlagView['targets'][number]) => (
                    <Space direction="vertical" size={0}>
                      {r.target.enabled
                        ? r.target.userGroups.length
                          ? t('flags.onForGroups', { groups: r.target.userGroups.join(', ') })
                          : t('flags.onForTenant')
                        : t('flags.offForTenant')}
                      {f.unmatchedGroups?.[r.tenantId]?.length ? (
                        <Typography.Text type="danger">
                          {t('flags.noOneHolds', { groups: f.unmatchedGroups[r.tenantId]!.join(', ') })}
                        </Typography.Text>
                      ) : null}
                    </Space>
                  ),
                },
                { title: t('flags.reason'), key: 'reason', render: (_: unknown, r: FlagView['targets'][number]) => r.target.reason },
                {
                  title: '',
                  key: 'x',
                  render: (_: unknown, r: FlagView['targets'][number]) => (
                    <Button
                      size="small"
                      onClick={() =>
                        void removeRule
                          .mutateAsync({ key: f.key, tenantId: r.tenantId, reason: t('flags.removeReason') })
                          .then(() => fb.done(t('flags.ruleRemoved')))
                          .catch(fb.failed)
                      }
                    >
                      {t('flags.removeRule')}
                    </Button>
                  ),
                },
              ]}
            />
          ),
        }}
      />

      <Modal
        open={editing !== null}
        title={editing === 'new' ? t('flags.new') : t('flags.edit')}
        onCancel={() => setEditing(null)}
        onOk={() => void submitEdit()}
        okButtonProps={{ loading: save.isPending }}
        okText={t('flags.save')}
        destroyOnHidden
        width={640}
      >
        {save.error ? <ConsoleProblem error={save.error} style={{ marginBottom: 12 }} /> : null}
        <Form form={form} layout="vertical" name="flag-form">
          <Form.Item name="key" label={t('flags.key')} rules={[{ required: true, pattern: /^[a-z]+(\.[a-z0-9_]+)+$/, message: t('flags.keyRule') }]}>
            <Input disabled={editing !== 'new'} placeholder="pay.new_ot_rule" />
          </Form.Item>
          <Form.Item name="module" label={t('flags.module')} rules={[{ required: true }]}>
            <Select options={FLAG_MODULES.map((m) => ({ value: m, label: m }))} />
          </Form.Item>
          <Form.Item name="descriptionVi" label={t('flags.descriptionVi')} rules={[{ required: true, whitespace: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="descriptionEn" label={t('flags.descriptionEn')} rules={[{ required: true, whitespace: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="enabledGlobally" label={t('flags.global')} valuePropName="checked">
            <Switch />
          </Form.Item>
          <Form.Item name="rings" label={t('flags.rings')}>
            <Checkbox.Group options={RINGS.map((r) => ({ value: r, label: t(`ring.${r}`) }))} />
          </Form.Item>
          <Form.Item name="plans" label={t('flags.plans')}>
            <Select mode="tags" tokenSeparators={[',', ' ']} />
          </Form.Item>
          <Form.Item name="effectiveFrom" label={t('flags.effectiveFrom')}>
            <DatePicker format="DD/MM/YYYY" />
          </Form.Item>
          <Form.Item name="rolloutPercent" label={t('flags.rolloutPercent')} rules={[{ type: 'number', min: 0, max: 100 }]}>
            <InputNumber min={0} max={100} addonAfter="%" />
          </Form.Item>
          <Form.Item name="optIn" valuePropName="checked">
            <Checkbox>{t('flags.optInAllowed')}</Checkbox>
          </Form.Item>
          <Form.Item name="archived" valuePropName="checked">
            <Checkbox>{t('flags.archive')}</Checkbox>
          </Form.Item>
          <Form.Item name="reason" label={t('flags.reason')} rules={[{ required: true, whitespace: true }]}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        open={ruleFor !== null}
        title={t('flags.addRuleFor', { key: ruleFor?.key ?? '' })}
        onCancel={() => setRuleFor(null)}
        onOk={() => void submitRule()}
        okButtonProps={{ loading: setRule.isPending }}
        okText={t('flags.save')}
        destroyOnHidden
      >
        {setRule.error ? <ConsoleProblem error={setRule.error} style={{ marginBottom: 12 }} /> : null}
        <Form form={ruleForm} layout="vertical" name="flag-rule-form">
          <Form.Item name="tenantId" label={t('flags.tenant')} rules={[{ required: true }]}>
            <TenantPicker />
          </Form.Item>
          <Form.Item name="enabled" label={t('flags.ruleOn')} valuePropName="checked">
            <Switch />
          </Form.Item>
          <Form.Item name="userGroups" label={t('flags.userGroups')} extra={t('flags.userGroupsHint')}>
            <Select mode="tags" tokenSeparators={[',', ' ']} />
          </Form.Item>
          <Form.Item name="reason" label={t('flags.reason')} rules={[{ required: true, whitespace: true }]}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </Modal>

      <ReasonModal
        open={resetTarget.target !== null}
        title={t('flags.resetTitle', { key: resetTarget.target?.key })}
        submitting={reset.isPending}
        error={reset.error}
        onCancel={resetTarget.close}
        onSubmit={(reason) => {
          const f = resetTarget.target;
          if (!f) return;
          void reset
            .mutateAsync({ key: f.key, reason })
            .then(() => {
              fb.done(t('flags.resetDone'));
              resetTarget.close();
            })
            .catch(() => undefined);
        }}
      />

      <ReasonModal
        open={killTarget.target !== null}
        title={killTarget.target?.killed ? t('flags.releaseTitle', { key: killTarget.target?.key }) : t('flags.killTitle', { key: killTarget.target?.key })}
        danger={!killTarget.target?.killed}
        submitting={kill.isPending}
        error={kill.error}
        onCancel={killTarget.close}
        onSubmit={(reason) => {
          const f = killTarget.target;
          if (!f) return;
          void kill
            .mutateAsync({ key: f.key, killed: !f.killed, reason })
            .then(() => {
              fb.done(f.killed ? t('flags.released') : t('flags.killedDone'));
              killTarget.close();
            })
            .catch(() => undefined);
        }}
      />
    </div>
  );
}
