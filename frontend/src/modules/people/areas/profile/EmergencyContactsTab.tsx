import { useEffect, useState, type ReactNode } from 'react';
import { Alert, Button, Card, Form, Input, InputNumber, List, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { applyFieldErrors, CodeLabel, CodeValueSelect, type ProfileTabProps } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { ProfileCodeLists, type EmergencyContactData, type EmergencyContactView, type LegacyNote, type MissingContact } from './api';
import { useConvertLegacy, useEmergencyContacts, useLegacyNotes, useMissingEmergencyContacts, useRemoveEmergencyContact, useSaveEmergencyContact } from './queries';
import './i18n';

/** Employee-profile tab "Emergency contacts" (BR-PPL-018), with conversion of Phase-1 free-text notes. */
export function EmergencyContactsTab({ personId, profile }: ProfileTabProps) {
  const { t } = useTranslation('people-profile');
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const canUpdate = usePermission(P.PERSON_UPDATE) && !profile.person.anonymised;
  const query = useEmergencyContacts(personId);
  const legacy = useLegacyNotes(personId, canUpdate);
  const remove = useRemoveEmergencyContact(personId);
  const [editing, setEditing] = useState<EmergencyContactView | 'new' | null>(null);
  const [converting, setConverting] = useState<LegacyNote | null>(null);

  return (
    <Space direction="vertical" size="large" style={{ width: '100%' }}>
      <div>
        {canUpdate ? (
          <div style={{ textAlign: 'right', marginBottom: 12 }}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
              {t('emergency.add')}
            </Button>
          </div>
        ) : null}
        <EmergencyContactsTable
          data={query.data}
          isLoading={query.isLoading}
          error={query.error}
          actions={
            canUpdate
              ? (c) => (
                  <Space size={0}>
                    <Button type="link" size="small" onClick={() => setEditing(c)}>
                      {tc('action.edit')}
                    </Button>
                    <ConfirmButton
                      type="link"
                      size="small"
                      danger
                      title={t('emergency.removeConfirm')}
                      onConfirm={async () => {
                        try {
                          await remove.mutateAsync(c.id);
                          fb.done(t('emergency.removed'));
                        } catch (e) {
                          fb.failed(e);
                        }
                      }}
                    >
                      {t('emergency.remove')}
                    </ConfirmButton>
                  </Space>
                )
              : undefined
          }
        />
      </div>
      {canUpdate && legacy.data && legacy.data.length > 0 ? (
        <Card size="small" title={t('emergency.legacyTitle')}>
          <Alert type="info" showIcon message={t('emergency.legacyIntro')} style={{ marginBottom: 12 }} />
          <List
            size="small"
            dataSource={legacy.data}
            renderItem={(n) => (
              <List.Item
                actions={[
                  <Button key="convert" type="link" size="small" onClick={() => setConverting(n)}>
                    {t('emergency.convert')}
                  </Button>,
                ]}
              >
                {n.text}
              </List.Item>
            )}
          />
        </Card>
      ) : null}
      <ContactDrawer
        personId={personId}
        editing={editing}
        converting={converting}
        onClose={() => {
          setEditing(null);
          setConverting(null);
        }}
      />
    </Space>
  );
}

/** Table of emergency contacts (also used read-only in ESS). */
export function EmergencyContactsTable({
  data,
  isLoading,
  error,
  actions,
}: {
  data: EmergencyContactView[] | undefined;
  isLoading?: boolean;
  error?: unknown;
  actions?: (c: EmergencyContactView) => ReactNode;
}) {
  const { t } = useTranslation('people-profile');
  const { t: tc } = useTranslation();
  return (
    <DataTable<EmergencyContactView>
      size="small"
      data={data}
      isLoading={isLoading}
      error={error}
      locale={{ emptyText: t('emergency.empty') }}
      columns={[
        { title: t('emergency.priority'), dataIndex: 'priority', align: 'right', width: 80 },
        { title: t('emergency.fullName'), dataIndex: 'fullName' },
        {
          title: t('emergency.relationship'),
          dataIndex: 'relationshipCode',
          render: (c: string | null) => <CodeLabel list={ProfileCodeLists.RELATIONSHIP} code={c} />,
        },
        { title: t('emergency.phone'), dataIndex: 'phone' },
        { title: t('emergency.email'), dataIndex: 'email', render: (v: string | null) => v ?? '—' },
        { title: t('emergency.address'), dataIndex: 'addressText', render: (v: string | null) => v ?? '—' },
        ...(actions ? [{ title: tc('field.actions'), key: 'actions', render: (_: unknown, c: EmergencyContactView) => actions(c) }] : []),
      ]}
    />
  );
}

function ContactDrawer({
  personId,
  editing,
  converting,
  onClose,
}: {
  personId: UUID;
  editing: EmergencyContactView | 'new' | null;
  converting: LegacyNote | null;
  onClose: () => void;
}) {
  const { t } = useTranslation('people-profile');
  const fb = useFeedback();
  const [form] = Form.useForm<EmergencyContactData>();
  const save = useSaveEmergencyContact(personId);
  const convert = useConvertLegacy(personId);
  const existing = editing && editing !== 'new' ? editing : null;
  const open = editing !== null || converting !== null;
  const mutation = converting ? convert : save;

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    save.reset();
    convert.reset();
    if (existing) form.setFieldsValue({ ...existing });
    else if (converting) form.setFieldsValue({ addressText: undefined, fullName: converting.text.slice(0, 200) });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: EmergencyContactData;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const contact: EmergencyContactData = {
      fullName: v.fullName.trim(),
      relationshipCode: v.relationshipCode ?? null,
      phone: v.phone.trim(),
      altPhone: v.altPhone?.trim() || null,
      email: v.email?.trim() || null,
      addressText: v.addressText?.trim() || null,
      priority: v.priority ?? null,
    };
    try {
      if (converting) {
        await convert.mutateAsync({ contactId: converting.contactId, contact });
        fb.done(t('emergency.converted'));
      } else {
        await save.mutateAsync({ id: existing?.id, version: existing?.version, contact });
        fb.saved(t('emergency.saved'));
      }
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={existing ? t('emergency.edit') : converting ? t('emergency.convert') : t('emergency.add')}
      onSubmit={() => void submit()}
      submitting={mutation.isPending}
      error={mutation.error}
      width={480}
    >
      {converting ? <Alert type="info" message={converting.text} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="fullName" label={t('emergency.fullName')} rules={[{ required: true, whitespace: true, message: t('emergency.fullNameRequired') }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="relationshipCode" label={t('emergency.relationship')}>
          <CodeValueSelect list={ProfileCodeLists.RELATIONSHIP} allowClear />
        </Form.Item>
        <Form.Item name="phone" label={t('emergency.phone')} rules={[{ required: true, whitespace: true, message: t('emergency.phoneRequired') }, { max: 30 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="altPhone" label={t('emergency.altPhone')} rules={[{ max: 30 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="email" label={t('emergency.email')} rules={[{ type: 'email' }, { max: 254 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="addressText" label={t('emergency.address')} rules={[{ max: 500 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
        <Form.Item name="priority" label={t('emergency.priority')}>
          <InputNumber min={1} max={9} precision={0} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

/** Active employees below the minimum number of emergency contacts (BR-PPL-018 completeness report). */
export function MissingEmergencyContactsPage() {
  const { t } = useTranslation('people-profile');
  const query = useMissingEmergencyContacts();
  return (
    <div>
      <PageHeader title={t('emergency.missingTitle')} subTitle={t('emergency.missingIntro')} />
      <DataTable<MissingContact>
        rowKey="employmentId"
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('certificates.employee'), key: 'person', render: (_, m) => (
              <Link to="/people/employees/$employmentId" params={{ employmentId: m.employmentId }} search={{ tab: 'emergencyContacts' }}>
                {m.employeeNo} – {m.fullName}
              </Link>
            ),
          },
          { title: t('emergency.count'), dataIndex: 'contacts', align: 'right' },
          { title: t('emergency.required'), dataIndex: 'required', align: 'right' },
        ]}
      />
    </div>
  );
}
