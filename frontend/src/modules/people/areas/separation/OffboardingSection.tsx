import { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  DatePicker,
  Form,
  Input,
  InputNumber,
  Progress,
  Radio,
  Rate,
  Select,
  Space,
  Switch,
  Table,
  Tag,
  Typography,
  Upload,
} from 'antd';
import { CheckCircleOutlined, EditOutlined, PlusOutlined, SendOutlined, UploadOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, DescriptionList, FormDrawer, MoneyInput, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatDateTime, formatMoney } from '@/shared/format';
import { applyFieldErrors, EmployeeSelect, fileForm, fromIsoDate, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { DocumentLink } from '../compliance/evidence';
import {
  ASSET_CATEGORIES,
  ASSET_STATUSES,
  EXIT_QUESTIONS,
  EXIT_REASONS,
  type AssetCategory,
  type AssetStatus,
  type AssetView,
  type ExitInterviewRequest,
  type ExitInterviewView,
  type ExitQuestion,
  type ExitReason,
  type HandoverView,
  type OffboardingOverview,
} from './offboardingApi';
import {
  useAddAsset,
  useInviteExitInterview,
  useOffboarding,
  useRecordExitInterview,
  useSaveHandover,
  useSignHandover,
  useUpdateAsset,
} from './offboardingQueries';
import { NS } from './parts';

const ASSET_COLOURS: Record<AssetStatus, string> = { PENDING: 'gold', RETURNED: 'green', LOST: 'red', DAMAGED: 'orange', WAIVED: 'default' };

/**
 * Offboarding hand-over of an approved separation (BR-PPL-062): readiness, the OFFBOARDING checklist with its
 * department clearances, assets to return, hand-over minutes (signed scan freezes them) and the optional exit
 * interview. Shown on the separation detail page; buttons need hr.offboarding.update.
 */
export function OffboardingSection({ separationId }: { separationId: UUID }) {
  const { t } = useTranslation(NS);
  const query = useOffboarding(separationId);
  const o = query.data;

  if (query.error) {
    return (
      <Card title={t('offboarding.title')} style={{ marginBottom: 16 }}>
        <ProblemAlert error={query.error} />
      </Card>
    );
  }
  if (!o) return <Card title={t('offboarding.title')} loading style={{ marginBottom: 16 }} />;

  return (
    <>
      <Card
        title={t('offboarding.title')}
        style={{ marginBottom: 16 }}
        extra={o.ready ? <Tag color="green" icon={<CheckCircleOutlined />}>{t('offboarding.ready')}</Tag> : <Tag color="gold">{t('offboarding.notReady')}</Tag>}
      >
        <DescriptionList
          items={[
            { label: t('field.lastWorkingDate'), value: formatDate(o.lastWorkingDate) },
            { label: t('offboarding.accessRevocationDate'), value: formatDate(o.accessRevocationDate) },
            { label: t('offboarding.assetsOutstanding'), value: o.assetsOutstanding },
            { label: t('offboarding.clearanceOpen'), value: o.clearanceOpen },
          ]}
        />
        <ChecklistSummary overview={o} />
      </Card>
      <AssetsCard overview={o} />
      <HandoverCard separationId={separationId} handover={o.handover ?? null} employmentId={o.employmentId} />
      <ExitInterviewCard separationId={separationId} interview={o.exitInterview ?? null} />
    </>
  );
}

function ChecklistSummary({ overview: o }: { overview: OffboardingOverview }) {
  const { t } = useTranslation(NS);
  const c = o.checklist;
  if (!c) return <Alert type="info" showIcon style={{ marginTop: 12 }} message={t('offboarding.noChecklist')} />;
  const pct = c.progress.total ? Math.round((c.progress.done * 100) / c.progress.total) : 0;
  return (
    <div style={{ marginTop: 12 }}>
      <Space wrap>
        <Typography.Text strong>{c.title ?? t('offboarding.checklist')}</Typography.Text>
        <Progress percent={pct} size="small" style={{ width: 160 }} />
        {c.progress.overdue > 0 ? <Tag color="red">{t('offboarding.overdueTasks', { count: c.progress.overdue })}</Tag> : null}
        <Link to="/people/checklists">{t('offboarding.openChecklists')}</Link>
      </Space>
      <Table
        size="small"
        rowKey="id"
        pagination={false}
        style={{ marginTop: 8 }}
        dataSource={c.tasks.filter((x) => x.category === 'CLEARANCE')}
        locale={{ emptyText: t('offboarding.noClearance') }}
        columns={[
          { title: t('offboarding.clearance'), dataIndex: 'title' },
          { title: t('offboarding.owner'), dataIndex: 'ownerRoleCode' },
          { title: t('offboarding.due'), dataIndex: 'dueDate', render: (d?: string | null) => formatDate(d) },
          {
            title: t('field.status'),
            dataIndex: 'status',
            render: (s: string, x) => <Tag color={s === 'DONE' ? 'green' : x.overdue ? 'red' : 'default'}>{t(`offboarding.taskStatus.${s}`, { defaultValue: s })}</Tag>,
          },
        ]}
      />
    </div>
  );
}

// ------------------------------------------------------------------------------------------------------ assets

function AssetsCard({ overview: o }: { overview: OffboardingOverview }) {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const [editing, setEditing] = useState<AssetView | 'new' | null>(null);
  const canUpdate = usePermission(P.OFFBOARDING_UPDATE);
  return (
    <Card
      title={t('offboarding.assets')}
      style={{ marginBottom: 16 }}
      extra={
        <PermissionGate anyOf={P.OFFBOARDING_UPDATE}>
          <Button icon={<PlusOutlined />} onClick={() => setEditing('new')}>
            {t('offboarding.addAsset')}
          </Button>
        </PermissionGate>
      }
    >
      <DataTable<AssetView>
        size="small"
        data={o.assets}
        locale={{ emptyText: t('offboarding.noAssets') }}
        columns={[
          { title: t('offboarding.assetName'), key: 'n', render: (_, a) => <>{a.assetName}{a.assetTag ? <Typography.Text type="secondary"> · {a.assetTag}</Typography.Text> : null}</> },
          { title: t('offboarding.assetCategory'), dataIndex: 'assetCategory', render: (c: AssetCategory) => t(`offboarding.category.${c}`, { defaultValue: c }) },
          { title: t('offboarding.quantity'), dataIndex: 'quantity' },
          { title: t('offboarding.owner'), dataIndex: 'ownerRoleCode' },
          { title: t('offboarding.returnDue'), dataIndex: 'returnDueDate', render: (d?: string | null) => formatDate(d) },
          { title: t('field.status'), dataIndex: 'status', render: (s: AssetStatus) => <Tag color={ASSET_COLOURS[s]}>{t(`offboarding.assetStatus.${s}`, { defaultValue: s })}</Tag> },
          { title: t('offboarding.returnedOn'), dataIndex: 'returnedOn', render: (d?: string | null) => formatDate(d) },
          { title: t('offboarding.value'), key: 'v', render: (_, a) => (a.valueAmount !== null && a.valueAmount !== undefined ? formatMoney(a.valueAmount, a.currencyCode ?? 'VND') : null) },
          { title: t('offboarding.condition'), dataIndex: 'conditionNote' },
          {
            title: tc('field.actions'),
            key: 'a',
            render: (_, a) =>
              canUpdate ? (
                <Button type="link" size="small" onClick={() => setEditing(a)}>
                  {a.status === 'PENDING' ? t('offboarding.recordReturn') : tc('action.edit')}
                </Button>
              ) : null,
          },
        ]}
      />
      <AssetDrawer separationId={o.separationId} asset={editing} lastWorkingDate={o.lastWorkingDate} onClose={() => setEditing(null)} />
    </Card>
  );
}

interface AssetValues {
  assetCategory: AssetCategory;
  assetName: string;
  assetTag?: string;
  quantity?: number;
  ownerRoleCode?: string;
  returnDueDate?: Dayjs | null;
  valueAmount?: number | null;
  status?: AssetStatus;
  returnedOn?: Dayjs | null;
  conditionNote?: string;
}

function AssetDrawer({
  separationId,
  asset,
  lastWorkingDate,
  onClose,
}: {
  separationId: UUID;
  asset: AssetView | 'new' | null;
  lastWorkingDate?: string | null;
  onClose: () => void;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<AssetValues>();
  const add = useAddAsset(separationId);
  const update = useUpdateAsset(separationId);
  const isNew = asset === 'new';
  const existing = asset && asset !== 'new' ? asset : null;
  const status = Form.useWatch('status', form);
  const m = isNew ? add : update;

  useEffect(() => {
    if (!asset) return;
    form.resetFields();
    add.reset();
    update.reset();
    if (existing) {
      form.setFieldsValue({
        assetCategory: existing.assetCategory,
        assetName: existing.assetName,
        assetTag: existing.assetTag ?? undefined,
        quantity: existing.quantity,
        ownerRoleCode: existing.ownerRoleCode ?? undefined,
        returnDueDate: fromIsoDate(existing.returnDueDate),
        valueAmount: existing.valueAmount ?? undefined,
        status: existing.status === 'PENDING' ? 'RETURNED' : existing.status,
        returnedOn: fromIsoDate(existing.returnedOn) ?? dayjs(),
        conditionNote: existing.conditionNote ?? undefined,
      });
    } else {
      form.setFieldsValue({ assetCategory: 'IT_EQUIPMENT', quantity: 1, returnDueDate: fromIsoDate(lastWorkingDate) });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset on open only
  }, [asset, form]);

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    const base = {
      assetCategory: v.assetCategory,
      assetName: v.assetName.trim(),
      assetTag: v.assetTag?.trim() || null,
      quantity: v.quantity ?? 1,
      ownerRoleCode: v.ownerRoleCode?.trim().toUpperCase() || null,
      returnDueDate: toIsoDate(v.returnDueDate),
      valueAmount: v.valueAmount ?? null,
    };
    try {
      if (existing) {
        await update.mutateAsync({
          assetId: existing.id,
          body: {
            ...base,
            status: v.status ?? existing.status,
            returnedOn: v.status === 'PENDING' ? null : toIsoDate(v.returnedOn),
            conditionNote: v.conditionNote?.trim() || null,
            version: existing.version,
          },
        });
      } else {
        await add.mutateAsync(base);
      }
      fb.saved();
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer
      open={asset !== null}
      onClose={onClose}
      title={isNew ? t('offboarding.addAsset') : t('offboarding.editAsset')}
      width={520}
      onSubmit={() => void submit()}
      submitting={m.isPending}
      error={m.error}
    >
      <Form<AssetValues> form={form} layout="vertical">
        <Space wrap align="start">
          <Form.Item name="assetCategory" label={t('offboarding.assetCategory')} rules={[{ required: true }]}>
            <Select style={{ width: 200 }} options={ASSET_CATEGORIES.map((c) => ({ value: c, label: t(`offboarding.category.${c}`) }))} />
          </Form.Item>
          <Form.Item name="quantity" label={t('offboarding.quantity')}>
            <InputNumber min={1} style={{ width: 100 }} />
          </Form.Item>
        </Space>
        <Form.Item name="assetName" label={t('offboarding.assetName')} rules={[{ required: true, whitespace: true, message: t('errors.asset-name-required') }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Space wrap align="start">
          <Form.Item name="assetTag" label={t('offboarding.assetTag')} rules={[{ max: 100 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="ownerRoleCode" label={t('offboarding.owner')} extra={t('offboarding.ownerHint')}>
            <Input style={{ textTransform: 'uppercase', width: 140 }} />
          </Form.Item>
        </Space>
        <Space wrap align="start">
          <Form.Item name="returnDueDate" label={t('offboarding.returnDue')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="valueAmount" label={t('offboarding.value')}>
            <MoneyInput currency="VND" />
          </Form.Item>
        </Space>
        {existing ? (
          <>
            <Form.Item name="status" label={t('field.status')} rules={[{ required: true }]}>
              <Radio.Group optionType="button" options={ASSET_STATUSES.map((s) => ({ value: s, label: t(`offboarding.assetStatus.${s}`) }))} />
            </Form.Item>
            {status && status !== 'PENDING' ? (
              <Form.Item name="returnedOn" label={t('offboarding.returnedOn')}>
                <DatePicker format={DATE_FORMAT} />
              </Form.Item>
            ) : null}
            {status === 'LOST' || status === 'DAMAGED' ? <Alert type="warning" showIcon message={t('offboarding.liabilityHint')} style={{ marginBottom: 16 }} /> : null}
            <Form.Item
              name="conditionNote"
              label={t('offboarding.condition')}
              rules={[{ max: 2000 }, { required: status === 'WAIVED', whitespace: true, message: t('offboarding.waiveNoteRequired') }]}
            >
              <Input.TextArea rows={2} />
            </Form.Item>
          </>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

// ---------------------------------------------------------------------------------------------------- hand-over

function HandoverCard({ separationId, handover: h, employmentId }: { separationId: UUID; handover: HandoverView | null; employmentId: UUID }) {
  const { t } = useTranslation(NS);
  const [editing, setEditing] = useState(false);
  const [signing, setSigning] = useState(false);
  const signed = h?.status === 'SIGNED';
  return (
    <Card
      title={t('offboarding.handover')}
      style={{ marginBottom: 16 }}
      extra={
        <PermissionGate anyOf={P.OFFBOARDING_UPDATE}>
          {signed ? null : (
            <Space wrap>
              <Button icon={<EditOutlined />} onClick={() => setEditing(true)}>
                {h ? t('offboarding.editHandover') : t('offboarding.recordHandover')}
              </Button>
              {h ? (
                <Button icon={<UploadOutlined />} onClick={() => setSigning(true)}>
                  {t('offboarding.uploadSigned')}
                </Button>
              ) : null}
            </Space>
          )}
        </PermissionGate>
      }
    >
      {h ? (
        <DescriptionList
          items={[
            { label: t('field.status'), value: <Tag color={signed ? 'green' : 'gold'}>{t(`offboarding.handoverStatus.${h.status}`, { defaultValue: h.status })}</Tag> },
            { label: t('offboarding.receiver'), value: h.receiverEmploymentId ? <Link to="/people/employees/$employmentId" params={{ employmentId: h.receiverEmploymentId }}>{h.receiverName ?? '—'}</Link> : null },
            { label: t('offboarding.handoverDate'), value: formatDate(h.handoverDate) },
            { label: t('offboarding.signedAt'), value: formatDateTime(h.signedAt), hideEmpty: true },
            { label: t('offboarding.signedMinutes'), value: h.documentId ? <DocumentLink documentId={h.documentId} /> : null, hideEmpty: true },
            { label: t('offboarding.workItems'), value: h.workItems ? <Typography.Paragraph style={{ whiteSpace: 'pre-wrap', margin: 0 }}>{h.workItems}</Typography.Paragraph> : null, span: 3 },
            { label: t('field.note'), value: h.notes, hideEmpty: true, span: 3 },
          ]}
        />
      ) : (
        <Typography.Text type="secondary">{t('offboarding.noHandover')}</Typography.Text>
      )}
      <HandoverDrawer open={editing} onClose={() => setEditing(false)} separationId={separationId} handover={h} employmentId={employmentId} />
      <SignDrawer open={signing} onClose={() => setSigning(false)} separationId={separationId} handover={h} />
    </Card>
  );
}

interface HandoverValues {
  receiverEmploymentId?: UUID | null;
  handoverDate?: Dayjs | null;
  workItems?: string;
  notes?: string;
}

function HandoverDrawer({
  open,
  onClose,
  separationId,
  handover: h,
  employmentId,
}: {
  open: boolean;
  onClose: () => void;
  separationId: UUID;
  handover: HandoverView | null;
  employmentId: UUID;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<HandoverValues>();
  const save = useSaveHandover(separationId);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    save.reset();
    form.setFieldsValue({
      receiverEmploymentId: h?.receiverEmploymentId ?? undefined,
      handoverDate: fromIsoDate(h?.handoverDate),
      workItems: h?.workItems ?? undefined,
      notes: h?.notes ?? undefined,
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset on open only
  }, [open, form]);

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await save.mutateAsync({
        receiverEmploymentId: v.receiverEmploymentId || null,
        handoverDate: toIsoDate(v.handoverDate),
        workItems: v.workItems?.trim() || null,
        notes: v.notes?.trim() || null,
        version: h?.version ?? null,
      });
      fb.saved();
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={t('offboarding.handover')} width={560} onSubmit={() => void submit()} submitting={save.isPending} error={save.error}>
      <Form<HandoverValues> form={form} layout="vertical">
        <Form.Item
          name="receiverEmploymentId"
          label={t('offboarding.receiver')}
          rules={[{ validator: (_, v) => (v && v === employmentId ? Promise.reject(new Error(t('errors.invalid-receiver'))) : Promise.resolve()) }]}
        >
          <EmployeeSelect />
        </Form.Item>
        <Form.Item name="handoverDate" label={t('offboarding.handoverDate')} extra={t('offboarding.handoverDateHint')}>
          <DatePicker format={DATE_FORMAT} />
        </Form.Item>
        <Form.Item name="workItems" label={t('offboarding.workItems')} rules={[{ max: 8000 }]}>
          <Input.TextArea rows={6} placeholder={t('offboarding.workItemsPlaceholder')} />
        </Form.Item>
        <Form.Item name="notes" label={t('field.note')} rules={[{ max: 4000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function SignDrawer({ open, onClose, separationId, handover: h }: { open: boolean; onClose: () => void; separationId: UUID; handover: HandoverView | null }) {
  const { t } = useTranslation(NS);
  const { t: tp } = useTranslation('people');
  const fb = useFeedback();
  const sign = useSignHandover(separationId);
  const [file, setFile] = useState<File | null>(null);

  useEffect(() => {
    if (open) {
      setFile(null);
      sign.reset();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset on open only
  }, [open]);

  const submit = async () => {
    if (!file) return;
    try {
      await sign.mutateAsync(fileForm(file));
      fb.done(t('offboarding.signedDone'));
      onClose();
    } catch {
      /* shown in the drawer */
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={t('offboarding.uploadSigned')}
      width={440}
      onSubmit={() => void submit()}
      submitting={sign.isPending}
      submitLabel={tp('common.upload')}
      error={sign.error}
    >
      {!h?.handoverDate ? <Alert type="warning" showIcon message={t('errors.handover-date-required')} style={{ marginBottom: 16 }} /> : null}
      <Alert type="info" showIcon message={t('offboarding.signHint')} style={{ marginBottom: 16 }} />
      <Upload
        maxCount={1}
        beforeUpload={(f) => {
          setFile(f);
          return false;
        }}
        onRemove={() => setFile(null)}
        fileList={file ? [{ uid: '1', name: file.name, status: 'done' }] : []}
      >
        <Button icon={<UploadOutlined />}>{t('offboarding.chooseFile')}</Button>
      </Upload>
    </FormDrawer>
  );
}

// ----------------------------------------------------------------------------------------------- exit interview

function ExitInterviewCard({ separationId, interview: x }: { separationId: UUID; interview: ExitInterviewView | null }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const invite = useInviteExitInterview(separationId);
  const [recording, setRecording] = useState(false);

  const onInvite = async () => {
    try {
      await invite.mutateAsync();
      fb.done(t('exit.invited'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Card
      title={t('exit.title')}
      style={{ marginBottom: 16 }}
      extra={
        <PermissionGate anyOf={P.OFFBOARDING_UPDATE}>
          <Space wrap>
            {x ? null : (
              <Button icon={<SendOutlined />} loading={invite.isPending} onClick={() => void onInvite()}>
                {t('exit.invite')}
              </Button>
            )}
            {x?.status === 'COMPLETED' || x?.status === 'DECLINED' ? null : (
              <Button icon={<EditOutlined />} onClick={() => setRecording(true)}>
                {t('exit.record')}
              </Button>
            )}
          </Space>
        </PermissionGate>
      }
    >
      {x ? <ExitInterviewDetails interview={x} /> : <Typography.Text type="secondary">{t('exit.notInvited')}</Typography.Text>}
      <ExitInterviewDrawer open={recording} onClose={() => setRecording(false)} separationId={separationId} />
    </Card>
  );
}

export function ExitInterviewDetails({ interview: x }: { interview: ExitInterviewView }) {
  const { t } = useTranslation(NS);
  return (
    <>
      <DescriptionList
        items={[
          { label: t('field.status'), value: <Tag>{t(`exit.status.${x.status}`, { defaultValue: x.status })}</Tag> },
          { label: t('exit.channel'), value: x.channel ? t(`exit.channels.${x.channel}`, { defaultValue: x.channel }) : null, hideEmpty: true },
          { label: t('exit.submittedAt'), value: formatDateTime(x.submittedAt), hideEmpty: true },
          ...(x.answersHidden
            ? []
            : [
                { label: t('exit.reason'), value: x.reasonCategory ? t(`exit.reasons.${x.reasonCategory}`, { defaultValue: x.reasonCategory }) : null, hideEmpty: true },
                { label: t('exit.wouldRejoin'), value: x.wouldRejoin === null || x.wouldRejoin === undefined ? null : x.wouldRejoin ? t('exit.yes') : t('exit.no'), hideEmpty: true },
                { label: t('exit.satisfaction'), value: x.satisfactionScore ? <Rate disabled value={x.satisfactionScore} /> : null, hideEmpty: true },
              ]),
        ]}
      />
      {x.answersHidden ? (
        <Alert type="info" showIcon style={{ marginTop: 12 }} message={t('exit.answersHidden')} />
      ) : (
        EXIT_QUESTIONS.filter((q) => x.answers?.[q]).map((q) => (
          <div key={q} style={{ marginTop: 12 }}>
            <Typography.Text strong>{t(`exit.questions.${q}`)}</Typography.Text>
            <Typography.Paragraph style={{ whiteSpace: 'pre-wrap', marginBottom: 0 }}>{x.answers[q]}</Typography.Paragraph>
          </div>
        ))
      )}
    </>
  );
}

export interface ExitValues {
  declined?: boolean;
  reasonCategory?: ExitReason;
  wouldRejoin?: boolean | null;
  satisfactionScore?: number;
  answers?: Partial<Record<ExitQuestion, string>>;
}

export function toExitRequest(v: ExitValues): ExitInterviewRequest {
  if (v.declined) return { declined: true };
  const answers: Partial<Record<ExitQuestion, string>> = {};
  for (const q of EXIT_QUESTIONS) {
    const a = v.answers?.[q]?.trim();
    if (a) answers[q] = a;
  }
  return {
    declined: false,
    reasonCategory: v.reasonCategory ?? null,
    wouldRejoin: v.wouldRejoin ?? null,
    satisfactionScore: v.satisfactionScore || null,
    answers,
  };
}

/** The survey fields, shared by HR's record drawer and the ESS page. */
export function ExitInterviewFields({ allowDecline = true }: { allowDecline?: boolean }) {
  const { t } = useTranslation(NS);
  const form = Form.useFormInstance<ExitValues>();
  const declined = Form.useWatch('declined', form);
  return (
    <>
      {allowDecline ? (
        <Form.Item name="declined" label={t('exit.declined')} valuePropName="checked">
          <Switch />
        </Form.Item>
      ) : null}
      {declined ? null : (
        <>
          <Form.Item name="reasonCategory" label={t('exit.reason')}>
            <Select allowClear options={EXIT_REASONS.map((r) => ({ value: r, label: t(`exit.reasons.${r}`) }))} />
          </Form.Item>
          <Space wrap size={32}>
            <Form.Item name="satisfactionScore" label={t('exit.satisfaction')}>
              <Rate />
            </Form.Item>
            <Form.Item name="wouldRejoin" label={t('exit.wouldRejoin')}>
              <Radio.Group options={[{ value: true, label: t('exit.yes') }, { value: false, label: t('exit.no') }]} />
            </Form.Item>
          </Space>
          {EXIT_QUESTIONS.map((q) => (
            <Form.Item key={q} name={['answers', q]} label={t(`exit.questions.${q}`)} rules={[{ max: 4000 }]}>
              <Input.TextArea rows={2} />
            </Form.Item>
          ))}
        </>
      )}
    </>
  );
}

function ExitInterviewDrawer({ open, onClose, separationId }: { open: boolean; onClose: () => void; separationId: UUID }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<ExitValues>();
  const record = useRecordExitInterview(separationId);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    record.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset on open only
  }, [open, form]);

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await record.mutateAsync(toExitRequest(v));
      fb.saved();
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={t('exit.recordTitle')} width={600} onSubmit={() => void submit()} submitting={record.isPending} error={record.error}>
      <Alert type="info" showIcon message={t('exit.recordHint')} style={{ marginBottom: 16 }} />
      <Form<ExitValues> form={form} layout="vertical">
        <ExitInterviewFields />
      </Form>
    </FormDrawer>
  );
}
