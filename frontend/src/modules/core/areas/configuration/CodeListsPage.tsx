import { Alert, Button, Card, Col, Form, Input, InputNumber, Row, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { localizedName } from '@/shared/format';
import {
  TENANT_LIST_CODE,
  codeListsApi,
  useCodeListMutation,
  useCodeLists,
  useCodeValues,
  valueAddBlocker,
  type CodeListInput,
  type CodeListView,
  type CodeValueInput,
  type CodeValueView,
} from './p2Api';
import { CONFIG_P2_NS } from './p2i18n';

const ORIGIN_COLOUR: Record<string, string> = { VENDOR: 'default', TENANT: 'blue', OVERRIDE: 'orange' };

/** The company's own code lists and values on top of the vendor lists (BR-CORE-083). */
export function CodeListsPage() {
  const { t, i18n } = useTranslation(CONFIG_P2_NS);
  const fb = useFeedback();
  const lists = useCodeLists();
  const [selected, setSelected] = useState<CodeListView | null>(null);
  const [listDrawer, setListDrawer] = useState<CodeListView | 'new' | null>(null);
  const [valueDrawer, setValueDrawer] = useState<CodeValueView | 'new' | null>(null);
  const values = useCodeValues(selected?.listCode ?? null);
  const vendorToggle = useCodeListMutation(({ value, off }: { value: string; off: boolean }) =>
    off ? codeListsApi.deactivateVendor(selected!.listCode, value) : codeListsApi.restoreVendor(selected!.listCode, value),
  );
  const blocker = selected ? valueAddBlocker(selected) : null;

  const toggle = async (v: CodeValueView, off: boolean) => {
    try {
      await vendorToggle.mutateAsync({ value: v.valueCode, off });
      await values.refetch();
      fb.done(off ? t('codeLists.deactivated') : t('codeLists.restored'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('codeLists.title')}
        subTitle={t('codeLists.subtitle')}
        extra={
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setListDrawer('new')}>
            {t('codeLists.addList')}
          </Button>
        }
      />
      <Row gutter={16}>
        <Col xs={24} lg={10}>
          <DataTable<CodeListView>
            rowKey="listCode"
            data={lists.data}
            isLoading={lists.isLoading}
            error={lists.error}
            onRow={(l) => ({ onClick: () => setSelected(l), style: { cursor: 'pointer' } })}
            rowClassName={(l) => (l.listCode === selected?.listCode ? 'ant-table-row-selected' : '')}
            columns={[
              { title: t('codeLists.field.listCode'), dataIndex: 'listCode' },
              { title: t('codeLists.field.name'), key: 'name', render: (_, l) => localizedName(l, i18n.language) },
              {
                title: t('codeLists.field.origin'),
                key: 'origin',
                render: (_, l) => (
                  <Space size={4}>
                    <Tag color={ORIGIN_COLOUR[l.origin]}>{t(`codeLists.origin.${l.origin}`)}</Tag>
                    {l.statutory ? <Tag color="red">{t('codeLists.statutory')}</Tag> : null}
                    {!l.active ? <StatusTag status="INACTIVE" /> : null}
                  </Space>
                ),
              },
            ]}
          />
        </Col>
        <Col xs={24} lg={14}>
          {selected ? (
            <Card
              title={`${selected.listCode} – ${localizedName(selected, i18n.language)}`}
              extra={
                <Space>
                  {selected.origin === 'TENANT' ? (
                    <Button size="small" onClick={() => setListDrawer(selected)}>
                      {t('codeLists.editList')}
                    </Button>
                  ) : null}
                  <Button size="small" type="primary" disabled={blocker !== null} onClick={() => setValueDrawer('new')}>
                    {t('codeLists.addValue')}
                  </Button>
                </Space>
              }
            >
              {blocker ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t(`codeLists.blocker.${blocker}`)} /> : null}
              <DataTable<CodeValueView>
                rowKey="valueCode"
                data={values.data}
                isLoading={values.isLoading}
                error={values.error}
                columns={[
                  { title: t('codeLists.field.valueCode'), dataIndex: 'valueCode' },
                  { title: t('codeLists.field.label'), key: 'label', render: (_, v) => (i18n.language.startsWith('en') ? v.labelEn : v.labelVi) },
                  { title: t('codeLists.field.origin'), dataIndex: 'origin', render: (o: string) => <Tag color={ORIGIN_COLOUR[o]}>{t(`codeLists.origin.${o}`)}</Tag> },
                  { title: t('codeLists.field.status'), dataIndex: 'active', render: (a: boolean) => <StatusTag status={a ? 'ACTIVE' : 'INACTIVE'} /> },
                  {
                    key: 'actions',
                    render: (_, v) => {
                      if (v.origin === 'TENANT') {
                        return (
                          <Button size="small" onClick={() => setValueDrawer(v)}>
                            {t('codeLists.edit')}
                          </Button>
                        );
                      }
                      if (v.origin === 'OVERRIDE') {
                        return (
                          <ConfirmButton size="small" title={t('codeLists.restoreConfirm')} onConfirm={() => toggle(v, false)}>
                            {t('codeLists.restore')}
                          </ConfirmButton>
                        );
                      }
                      return (
                        <ConfirmButton size="small" title={t('codeLists.deactivateConfirm')} onConfirm={() => toggle(v, true)}>
                          {t('codeLists.deactivate')}
                        </ConfirmButton>
                      );
                    },
                  },
                ]}
              />
            </Card>
          ) : (
            <Alert type="info" message={t('codeLists.pick')} />
          )}
        </Col>
      </Row>
      <ListDrawer list={listDrawer} onClose={() => setListDrawer(null)} />
      {selected ? (
        <ValueDrawer
          listCode={selected.listCode}
          value={valueDrawer}
          onClose={() => setValueDrawer(null)}
          onSaved={() => void values.refetch()}
        />
      ) : null}
    </div>
  );
}

function ListDrawer({ list, onClose }: { list: CodeListView | 'new' | null; onClose: () => void }) {
  const { t } = useTranslation(CONFIG_P2_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<CodeListInput>();
  const existing = list && list !== 'new' ? list : null;
  const save = useCodeListMutation((b: CodeListInput) =>
    existing ? codeListsApi.updateList(existing.listCode, b) : codeListsApi.createList(b),
  );
  useEffect(() => {
    if (!list) return;
    form.resetFields();
    if (existing) form.setFieldsValue(existing);
  }, [list, existing, form]);

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await save.mutateAsync({ ...v, active: v.active ?? true });
      fb.done(t('codeLists.saved'));
      onClose();
    } catch {
      /* drawer alert */
    }
  };

  return (
    <FormDrawer
      open={list !== null}
      onClose={onClose}
      title={existing ? t('codeLists.editList') : t('codeLists.addList')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form<CodeListInput> form={form} layout="vertical">
        <Form.Item
          name="listCode"
          label={t('codeLists.field.listCode')}
          extra={t('codeLists.listCodeHint')}
          rules={[{ required: true, pattern: TENANT_LIST_CODE, message: t('codeLists.listCodeHint') }]}
        >
          <Input disabled={!!existing} />
        </Form.Item>
        <Form.Item name="nameVi" label={t('codeLists.field.nameVi')} rules={[{ required: true, message: t('codeLists.required') }]}>
          <Input />
        </Form.Item>
        <Form.Item name="nameEn" label={t('codeLists.field.nameEn')} rules={[{ required: true, message: t('codeLists.required') }]}>
          <Input />
        </Form.Item>
        <Form.Item name="description" label={t('codeLists.field.description')}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function ValueDrawer({
  listCode,
  value,
  onClose,
  onSaved,
}: {
  listCode: string;
  value: CodeValueView | 'new' | null;
  onClose: () => void;
  onSaved: () => void;
}) {
  const { t } = useTranslation(CONFIG_P2_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<CodeValueInput>();
  const existing = value && value !== 'new' ? value : null;
  const save = useCodeListMutation((b: CodeValueInput) =>
    existing ? codeListsApi.updateValue(listCode, existing.valueCode, b) : codeListsApi.addValue(listCode, b),
  );
  useEffect(() => {
    if (!value) return;
    form.resetFields();
    if (existing) form.setFieldsValue(existing);
  }, [value, existing, form]);

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await save.mutateAsync({ ...v, version: existing?.version, active: existing ? existing.active : true });
      fb.done(t('codeLists.saved'));
      onSaved();
      onClose();
    } catch {
      /* drawer alert */
    }
  };

  return (
    <FormDrawer
      open={value !== null}
      onClose={onClose}
      title={existing ? t('codeLists.edit') : t('codeLists.addValue')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form<CodeValueInput> form={form} layout="vertical" initialValues={{ sortOrder: 100 }}>
        <Form.Item name="valueCode" label={t('codeLists.field.valueCode')} rules={[{ required: true, message: t('codeLists.required') }]}>
          <Input disabled={!!existing} />
        </Form.Item>
        <Form.Item name="labelVi" label={t('codeLists.field.labelVi')} rules={[{ required: true, message: t('codeLists.required') }]}>
          <Input />
        </Form.Item>
        <Form.Item name="labelEn" label={t('codeLists.field.labelEn')} rules={[{ required: true, message: t('codeLists.required') }]}>
          <Input />
        </Form.Item>
        <Form.Item name="sortOrder" label={t('codeLists.field.sortOrder')}>
          <InputNumber min={0} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
