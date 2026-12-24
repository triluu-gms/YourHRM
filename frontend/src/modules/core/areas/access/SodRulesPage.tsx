import { Alert, Button, Form, Input, Select, Space, Tabs, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { usePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { usePermissionCatalogue } from './queries';
import {
  SOD_ENFORCEMENTS,
  SOD_RULE_TYPES,
  useDeleteSodRule,
  useSaveSodRule,
  useSodConflicts,
  useSodRules,
  type SodRule,
  type SodRuleInput,
  type UserConflict,
} from './p2Api';
import { ACCESS_P2_NS } from './p2i18n';

/** Segregation-of-duties rules and the report of users who break them today (BR-CORE-037). */
export function SodRulesPage() {
  const { t } = useTranslation(ACCESS_P2_NS);
  const fb = useFeedback();
  const canManage = usePermission(P.SOD_RULE_MANAGE);
  const [tab, setTab] = useState('rules');
  const [editing, setEditing] = useState<SodRule | 'new' | null>(null);
  const rules = useSodRules();
  const conflicts = useSodConflicts(tab === 'conflicts');
  const remove = useDeleteSodRule();

  const doDelete = async (r: SodRule) => {
    try {
      await remove.mutateAsync(r.id);
      fb.done(t('sod.deleted'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('sod.title')}
        subTitle={t('sod.subtitle')}
        extra={
          canManage ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
              {t('sod.add')}
            </Button>
          ) : null
        }
      />
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('sod.sameActorHint')} data-testid="sod-same-actor-hint" />
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          {
            key: 'rules',
            label: t('sod.tabRules'),
            children: (
              <DataTable<SodRule>
                data={rules.data}
                isLoading={rules.isLoading}
                error={rules.error}
                columns={[
                  {
                    title: t('sod.field.code'),
                    key: 'code',
                    render: (_, r) => (
                      <Space size={4}>
                        <span>{r.code}</span>
                        {r.system ? <Tag>{t('sod.system')}</Tag> : null}
                      </Space>
                    ),
                  },
                  { title: t('sod.field.name'), dataIndex: 'name' },
                  { title: t('sod.field.ruleType'), dataIndex: 'ruleType', render: (v: string) => t(`sod.ruleType.${v}`) },
                  { title: t('sod.field.permissionA'), dataIndex: 'permissionA' },
                  { title: t('sod.field.permissionB'), dataIndex: 'permissionB' },
                  {
                    title: t('sod.field.enforcement'),
                    dataIndex: 'enforcement',
                    render: (v: string) => <Tag color={v === 'BLOCK' ? 'red' : 'gold'}>{t(`sod.enforcement.${v}`)}</Tag>,
                  },
                  { title: t('sod.field.status'), dataIndex: 'status', render: (v: string) => <StatusTag status={v} /> },
                  {
                    key: 'actions',
                    render: (_, r) =>
                      canManage ? (
                        <Space>
                          <Button size="small" onClick={() => setEditing(r)}>
                            {t('sod.edit')}
                          </Button>
                          {!r.system ? (
                            <ConfirmButton size="small" danger title={t('sod.deleteConfirm')} onConfirm={() => doDelete(r)}>
                              ✕
                            </ConfirmButton>
                          ) : null}
                        </Space>
                      ) : null,
                  },
                ]}
              />
            ),
          },
          {
            key: 'conflicts',
            label: t('sod.tabConflicts'),
            children: (
              <DataTable<UserConflict>
                rowKey={(c) => `${c.userId}-${c.ruleCode}`}
                data={conflicts.data}
                isLoading={conflicts.isLoading}
                error={conflicts.error}
                locale={{ emptyText: t('sod.noConflicts') }}
                columns={[
                  { title: t('sod.field.user'), key: 'user', render: (_, c) => c.displayName || c.login },
                  { title: t('sod.field.code'), dataIndex: 'ruleCode' },
                  {
                    title: t('sod.field.enforcement'),
                    dataIndex: 'enforcement',
                    render: (v: string) => <Tag color={v === 'BLOCK' ? 'red' : 'gold'}>{t(`sod.enforcement.${v}`)}</Tag>,
                  },
                  { title: t('sod.field.rolesA'), dataIndex: 'rolesA', render: (v: string[]) => v.join(', ') },
                  { title: t('sod.field.rolesB'), dataIndex: 'rolesB', render: (v: string[]) => v.join(', ') },
                ]}
              />
            ),
          },
        ]}
      />
      <SodRuleDrawer rule={editing} onClose={() => setEditing(null)} />
    </div>
  );
}

function SodRuleDrawer({ rule, onClose }: { rule: SodRule | 'new' | null; onClose: () => void }) {
  const { t } = useTranslation(ACCESS_P2_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<SodRuleInput>();
  const save = useSaveSodRule();
  const permissions = usePermissionCatalogue();
  const ruleType = Form.useWatch('ruleType', form);
  const existing = rule && rule !== 'new' ? rule : null;

  useEffect(() => {
    if (!rule) return;
    form.resetFields();
    if (existing) form.setFieldsValue(existing);
  }, [rule, existing, form]);

  const permissionOptions = (permissions.data ?? []).map((p) => ({ value: p.code, label: p.code }));
  const required = [{ required: true, message: t('sod.required') }];

  const submit = async () => {
    let values: SodRuleInput;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({ id: existing?.id, body: { ...values, version: existing?.version } });
      fb.done(t('sod.saved'));
      onClose();
    } catch {
      /* shown by the drawer's ProblemAlert */
    }
  };

  return (
    <FormDrawer
      open={rule !== null}
      onClose={onClose}
      title={existing ? t('sod.edit') : t('sod.add')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
      width={520}
    >
      <Form<SodRuleInput>
        form={form}
        layout="vertical"
        initialValues={{ ruleType: 'PERMISSION_PAIR', enforcement: 'BLOCK', status: 'ACTIVE' }}
      >
        <Form.Item name="code" label={t('sod.field.code')} rules={required}>
          <Input disabled={!!existing} maxLength={60} />
        </Form.Item>
        <Form.Item name="name" label={t('sod.field.name')} rules={required}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="ruleType" label={t('sod.field.ruleType')} rules={required}>
          <Select options={SOD_RULE_TYPES.map((v) => ({ value: v, label: t(`sod.ruleType.${v}`) }))} />
        </Form.Item>
        <Form.Item name="permissionA" label={t('sod.field.permissionA')} rules={required}>
          <Select showSearch options={permissionOptions} loading={permissions.isLoading} />
        </Form.Item>
        <Form.Item name="permissionB" label={t('sod.field.permissionB')} rules={required}>
          <Select showSearch options={permissionOptions} loading={permissions.isLoading} />
        </Form.Item>
        {ruleType === 'SAME_ACTOR' ? (
          <>
            <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('sod.sameActorHint')} />
            <Form.Item name="processTypeCode" label={t('sod.field.processTypeCode')}>
              <Input />
            </Form.Item>
          </>
        ) : null}
        <Form.Item name="enforcement" label={t('sod.field.enforcement')} rules={required}>
          <Select options={SOD_ENFORCEMENTS.map((v) => ({ value: v, label: t(`sod.enforcement.${v}`) }))} />
        </Form.Item>
        <Form.Item name="status" label={t('sod.field.status')} rules={required}>
          <Select options={['ACTIVE', 'INACTIVE'].map((v) => ({ value: v, label: <StatusTag status={v} /> }))} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
