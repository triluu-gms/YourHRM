import { useEffect, useState } from 'react';
import { Alert, Button, Card, Checkbox, DatePicker, Form, Input, Space, Switch, Tag, Typography, Upload } from 'antd';
import { PlusOutlined, UploadOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, DescriptionList, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate } from '@/shared/format';
import { applyFieldErrors, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { DocumentLink } from '../compliance/evidence';
import { BUILTIN_OBLIGATIONS, type ObligationStatus, type ObligationView, type OpenObligation } from './offboardingApi';
import {
  useAddObligation,
  useCompleteObligation,
  useOpenObligations,
  usePostSeparation,
  useRecordObligationRequest,
  useSetRehire,
  useWaiveObligation,
} from './offboardingQueries';
import { NS } from './parts';

const STATUS_COLOURS: Record<ObligationStatus, string> = {
  AWAITING_REQUEST: 'default',
  OPEN: 'blue',
  DONE: 'green',
  WAIVED: 'default',
  CANCELLED: 'default',
};

export function ObligationStatusTag({ o }: { o: ObligationView }) {
  const { t } = useTranslation(NS);
  return (
    <Space size={4}>
      <Tag color={STATUS_COLOURS[o.status] ?? 'default'}>{t(`postSep.status.${o.status}`, { defaultValue: o.status })}</Tag>
      {o.overdue ? <Tag color="red">{t('postSep.overdue')}</Tag> : null}
    </Space>
  );
}

/** Built-in obligations translated; tenant-specific ones by their title. */
export function useObligationLabel() {
  const { t } = useTranslation(NS);
  return (o: ObligationView) =>
    (BUILTIN_OBLIGATIONS as readonly string[]).includes(o.obligationCode)
      ? t(`postSep.code.${o.obligationCode}`)
      : (o.title ?? o.obligationCode);
}

const isOpen = (o: ObligationView) => o.status === 'OPEN' || o.status === 'AWAITING_REQUEST';

type Action = { kind: 'request' | 'complete' | 'waive'; o: ObligationView } | null;

/** Row buttons of an obligation (record the request, complete with evidence, waive); POST_SEPARATION_UPDATE. */
function ObligationButtons({ o, onAction }: { o: ObligationView; onAction: (a: Action) => void }) {
  const { t } = useTranslation(NS);
  if (!isOpen(o)) return null;
  return (
    <PermissionGate anyOf={P.POST_SEPARATION_UPDATE}>
      <Space size={0} wrap>
        {o.status === 'AWAITING_REQUEST' ? (
          <Button type="link" size="small" onClick={() => onAction({ kind: 'request', o })}>
            {t('postSep.recordRequest')}
          </Button>
        ) : null}
        <Button type="link" size="small" onClick={() => onAction({ kind: 'complete', o })}>
          {t('postSep.complete')}
        </Button>
        <Button type="link" size="small" danger onClick={() => onAction({ kind: 'waive', o })}>
          {t('postSep.waive')}
        </Button>
      </Space>
    </PermissionGate>
  );
}

function ObligationDrawers({ action, onClose }: { action: Action; onClose: () => void }) {
  return (
    <>
      <RequestDrawer o={action?.kind === 'request' ? action.o : null} onClose={onClose} />
      <CompleteDrawer o={action?.kind === 'complete' ? action.o : null} onClose={onClose} />
      <WaiveDrawer o={action?.kind === 'waive' ? action.o : null} onClose={onClose} />
    </>
  );
}

// -------------------------------------------------------------------------------------- separation detail section

/**
 * Post-separation obligations of one separation (BR-PPL-076): the statutory duties with their due dates (SI book,
 * original documents, work confirmation and PIT certificate on request), extra tenant obligations, the rehire flag,
 * the SI-book custody and the read-only ESS window.
 */
export function PostSeparationSection({ separationId }: { separationId: UUID }) {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const label = useObligationLabel();
  const query = usePostSeparation(separationId);
  const rehire = useSetRehire(separationId);
  const canUpdate = usePermission(P.POST_SEPARATION_UPDATE);
  const [action, setAction] = useState<Action>(null);
  const [adding, setAdding] = useState(false);
  const v = query.data;

  const onRehire = async (eligible: boolean) => {
    try {
      await rehire.mutateAsync(eligible);
      fb.saved();
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Card
      title={t('postSep.title')}
      style={{ marginBottom: 16 }}
      extra={
        <PermissionGate anyOf={P.POST_SEPARATION_UPDATE}>
          <Button icon={<PlusOutlined />} onClick={() => setAdding(true)}>
            {t('postSep.add')}
          </Button>
        </PermissionGate>
      }
    >
      {query.error ? <ProblemAlert error={query.error} /> : null}
      {v ? (
        <DescriptionList
          items={[
            { label: t('field.terminationDate'), value: formatDate(v.terminationDate) },
            {
              label: t('field.rehireEligible'),
              value: (
                <Switch
                  aria-label={t('field.rehireEligible')}
                  checked={!!v.rehireEligible}
                  disabled={!canUpdate}
                  loading={rehire.isPending}
                  onChange={(c) => void onRehire(c)}
                />
              ),
            },
            { label: t('postSep.essReadOnlyUntil'), value: formatDate(v.essReadOnlyUntil) },
            {
              label: t('postSep.siBookCustody'),
              value: v.siBookCustody ? t(`postSep.custody.${v.siBookCustody}`, { defaultValue: v.siBookCustody }) : null,
            },
          ]}
        />
      ) : null}
      <DataTable<ObligationView>
        size="small"
        data={v?.obligations}
        isLoading={query.isLoading}
        locale={{ emptyText: t('postSep.empty') }}
        style={{ marginTop: 12 }}
        columns={[
          { title: t('postSep.obligation'), key: 'o', render: (_, o) => label(o) },
          { title: t('field.status'), key: 's', render: (_, o) => <ObligationStatusTag o={o} /> },
          { title: t('postSep.requestedOn'), dataIndex: 'requestedOn', render: (d?: string | null) => formatDate(d) },
          { title: t('postSep.dueDate'), key: 'due', render: (_, o) => (o.dueDate ? formatDate(o.dueDate) : isOpen(o) && o.status === 'OPEN' ? <Typography.Text type="warning">{t('postSep.dueUnset')}</Typography.Text> : null) },
          { title: t('postSep.doneOn'), dataIndex: 'doneOn', render: (d?: string | null) => formatDate(d) },
          { title: t('field.note'), dataIndex: 'note' },
          { title: t('postSep.document'), dataIndex: 'documentId', render: (id?: string | null) => (id ? <DocumentLink documentId={id} /> : null) },
          { title: tc('field.actions'), key: 'a', render: (_, o) => <ObligationButtons o={o} onAction={setAction} /> },
        ]}
      />
      <ObligationDrawers action={action} onClose={() => setAction(null)} />
      <AddObligationDrawer separationId={separationId} open={adding} onClose={() => setAdding(false)} />
    </Card>
  );
}

// ------------------------------------------------------------------------------------------------ work list page

/** HR work list of open post-separation obligations in scope, earliest due first (BR-PPL-076). */
export function PostSeparationListPage() {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const label = useObligationLabel();
  const [overdueOnly, setOverdueOnly] = useState(false);
  const query = useOpenObligations(overdueOnly);
  const [action, setAction] = useState<Action>(null);

  return (
    <div>
      <PageHeader title={t('postSep.listTitle')}>
        <Checkbox checked={overdueOnly} onChange={(e) => setOverdueOnly(e.target.checked)}>
          {t('postSep.overdueOnly')}
        </Checkbox>
      </PageHeader>
      <DataTable<OpenObligation>
        rowKey={(r) => r.obligation.id}
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('postSep.listEmpty') }}
        columns={[
          {
            title: t('field.employee'),
            key: 'e',
            render: (_, r) => (
              <Link to="/people/separations/$separationId" params={{ separationId: r.separationId }}>
                {r.employeeNo} · {r.employeeName}
              </Link>
            ),
          },
          { title: t('field.terminationDate'), dataIndex: 'terminationDate', render: (d?: string | null) => formatDate(d) },
          { title: t('postSep.obligation'), key: 'o', render: (_, r) => label(r.obligation) },
          { title: t('field.status'), key: 's', render: (_, r) => <ObligationStatusTag o={r.obligation} /> },
          { title: t('postSep.dueDate'), key: 'due', render: (_, r) => (r.obligation.dueDate ? formatDate(r.obligation.dueDate) : t('postSep.dueUnset')) },
          { title: tc('field.actions'), key: 'a', render: (_, r) => <ObligationButtons o={r.obligation} onAction={setAction} /> },
        ]}
      />
      <ObligationDrawers action={action} onClose={() => setAction(null)} />
    </div>
  );
}

// ------------------------------------------------------------------------------------------------------- drawers

function RequestDrawer({ o, onClose }: { o: ObligationView | null; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const label = useObligationLabel();
  const [form] = Form.useForm<{ requestedOn?: Dayjs | null }>();
  const request = useRecordObligationRequest();

  useEffect(() => {
    if (!o) return;
    form.resetFields();
    request.reset();
    form.setFieldsValue({ requestedOn: dayjs() });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset on open only
  }, [o, form]);

  const submit = async () => {
    if (!o) return;
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await request.mutateAsync({ id: o.id, version: o.version, requestedOn: toIsoDate(v.requestedOn) });
      fb.saved();
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={o !== null} onClose={onClose} title={t('postSep.recordRequest')} width={440} onSubmit={() => void submit()} submitting={request.isPending} error={request.error}>
      {o ? <Typography.Paragraph strong>{label(o)}</Typography.Paragraph> : null}
      <Alert type="info" showIcon message={t('postSep.requestHint')} style={{ marginBottom: 16 }} />
      <Form form={form} layout="vertical">
        <Form.Item name="requestedOn" label={t('postSep.requestedOn')} rules={[{ required: true }]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function CompleteDrawer({ o, onClose }: { o: ObligationView | null; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const { t: tp } = useTranslation('people');
  const fb = useFeedback();
  const label = useObligationLabel();
  const [form] = Form.useForm<{ doneOn?: Dayjs | null; note?: string }>();
  const [file, setFile] = useState<File | null>(null);
  const complete = useCompleteObligation();

  useEffect(() => {
    if (!o) return;
    form.resetFields();
    complete.reset();
    setFile(null);
    form.setFieldsValue({ doneOn: dayjs() });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset on open only
  }, [o, form]);

  const submit = async () => {
    if (!o) return;
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await complete.mutateAsync({ id: o.id, version: o.version, doneOn: toIsoDate(v.doneOn), note: v.note?.trim() || null, file });
      fb.saved();
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={o !== null} onClose={onClose} title={t('postSep.complete')} width={440} onSubmit={() => void submit()} submitting={complete.isPending} error={complete.error}>
      {o ? <Typography.Paragraph strong>{label(o)}</Typography.Paragraph> : null}
      {o?.obligationCode === 'SI_BOOK_RETURN' ? <Alert type="info" showIcon message={t('postSep.siBookHint')} style={{ marginBottom: 16 }} /> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="doneOn" label={t('postSep.doneOn')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="note" label={t('field.note')} rules={[{ max: 2000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
        <Form.Item label={t('postSep.document')} extra={t('postSep.documentHint')}>
          <Upload
            maxCount={1}
            beforeUpload={(f) => {
              setFile(f);
              return false;
            }}
            onRemove={() => setFile(null)}
            fileList={file ? [{ uid: '1', name: file.name, status: 'done' }] : []}
          >
            <Button icon={<UploadOutlined />}>{tp('common.upload')}</Button>
          </Upload>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function WaiveDrawer({ o, onClose }: { o: ObligationView | null; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const label = useObligationLabel();
  const [form] = Form.useForm<{ note: string }>();
  const waive = useWaiveObligation();

  useEffect(() => {
    if (!o) return;
    form.resetFields();
    waive.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset on open only
  }, [o, form]);

  const submit = async () => {
    if (!o) return;
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await waive.mutateAsync({ id: o.id, version: o.version, note: v.note.trim() });
      fb.saved();
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={o !== null} onClose={onClose} title={t('postSep.waive')} width={440} onSubmit={() => void submit()} submitting={waive.isPending} error={waive.error}>
      {o ? <Typography.Paragraph strong>{label(o)}</Typography.Paragraph> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="note" label={t('postSep.waiveReason')} rules={[{ required: true, whitespace: true, message: t('errors.reason-required') }, { max: 2000 }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function AddObligationDrawer({ separationId, open, onClose }: { separationId: UUID; open: boolean; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ code: string; title: string; dueDate?: Dayjs | null }>();
  const add = useAddObligation(separationId);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    add.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset on open only
  }, [open, form]);

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await add.mutateAsync({ code: v.code.trim().toUpperCase(), title: v.title.trim(), dueDate: toIsoDate(v.dueDate) });
      fb.saved();
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={t('postSep.add')} width={440} onSubmit={() => void submit()} submitting={add.isPending} error={add.error}>
      <Form form={form} layout="vertical">
        <Form.Item name="code" label={t('postSep.code.label')} rules={[{ required: true, pattern: /^[A-Za-z][A-Za-z0-9_]{1,39}$/, message: t('errors.invalid-obligation') }]}>
          <Input placeholder="TRAINING_BOND_CERT" style={{ textTransform: 'uppercase' }} />
        </Form.Item>
        <Form.Item name="title" label={t('postSep.obligationTitle')} rules={[{ required: true, whitespace: true, message: t('errors.invalid-obligation') }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="dueDate" label={t('postSep.dueDate')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
