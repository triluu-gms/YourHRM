import { useState } from 'react';
import { Alert, Button, DatePicker, Drawer, Form, Input, Modal, Select, Space, Tag, Tooltip, Typography } from 'antd';
import { CloudUploadOutlined, DownloadOutlined, HistoryOutlined, LockOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ApiProblem, type ISODate, type UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import type { FileView, OutputEvent, OutputKind, TemplateProblem } from './api';
import { LegalEntityLabel, LegalEntityPicker, reauthenticate, useBilingual } from './common';
import { useDownloadOutput, useMarkUploaded, useOutputFiles, useOutputKinds } from './queries';
import { ProblemList } from './StatutoryTemplatesPage';
import { FILES_NS } from './i18n';

const LIMITS = [50, 100, 200, 500];

type Blocked = { kind: 'step-up'; file: FileView } | { kind: 'xml'; problems: TemplateProblem[]; version?: string | null; formCode?: string | null };

/**
 * The output file centre (US-SAAS-052): bank payment files, GL journals, PIT XML returns and e-PIT certificates made
 * by the modules in one list; download (step-up for bank files, statutory XML validated first), the "uploaded to
 * bank / eTax / accounting" mark and the file's history.
 */
export function OutputFilesPage() {
  const { t } = useTranslation(FILES_NS);
  const pick = useBilingual();
  const fb = useFeedback();
  const kinds = useOutputKinds();
  const [kind, setKind] = useState<string[]>([]);
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [range, setRange] = useState<[Dayjs | null, Dayjs | null] | null>(null);
  const [limit, setLimit] = useState(100);
  const q = useOutputFiles({
    kind: kind.length ? kind : undefined,
    legalEntityId,
    from: range?.[0]?.format('YYYY-MM-DD'),
    to: range?.[1]?.format('YYYY-MM-DD'),
    limit,
  });
  const download = useDownloadOutput();
  const [blocked, setBlocked] = useState<Blocked | null>(null);
  const [marking, setMarking] = useState<FileView | null>(null);
  const [history, setHistory] = useState<FileView | null>(null);

  const onDownload = async (f: FileView) => {
    try {
      const name = await download.mutateAsync({ kind: f.file.kind, id: f.file.id, fallback: `${f.file.kind}-${f.file.reference ?? f.file.id}` });
      fb.done(t('outputs.downloaded', { fileName: name }));
    } catch (e) {
      if (e instanceof ApiProblem && e.code === 'step-up-required') setBlocked({ kind: 'step-up', file: f });
      else if (e instanceof ApiProblem && e.code === 'statutory-xml-invalid') {
        const p = e.problem;
        setBlocked({
          kind: 'xml',
          problems: Array.isArray(p.problems) ? (p.problems as TemplateProblem[]) : [],
          version: typeof p.version === 'string' ? p.version : null,
          formCode: typeof p.formCode === 'string' ? p.formCode : f.kind.formCode,
        });
      } else fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('outputs.title')} subTitle={t('outputs.subTitle')}>
        <Space wrap>
          <Select<string[]>
            mode="multiple"
            allowClear
            aria-label={t('outputs.kind')}
            placeholder={t('outputs.allKinds')}
            style={{ minWidth: 280 }}
            loading={kinds.isLoading}
            value={kind}
            onChange={setKind}
            options={(kinds.data ?? []).map((k) => ({ value: k.code, label: pick(k.nameVi, k.nameEn, k.code) }))}
          />
          <LegalEntityPicker aria-label={t('outputs.legalEntity')} placeholder={t('outputs.allLegalEntities')} style={{ width: 240 }} value={legalEntityId} onChange={setLegalEntityId} />
          <DatePicker.RangePicker
            format={DATE_FORMAT}
            aria-label={t('outputs.period')}
            placeholder={[t('outputs.from'), t('outputs.to')]}
            value={range}
            onChange={(v) => setRange(v)}
          />
          <Select<number>
            aria-label={t('outputs.limit')}
            style={{ width: 140 }}
            value={limit}
            onChange={setLimit}
            options={LIMITS.map((n) => ({ value: n, label: t('outputs.limitValue', { count: n }) }))}
          />
        </Space>
      </PageHeader>
      {kinds.error ? <ProblemAlert error={kinds.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<FileView>
        rowKey={(f) => `${f.file.kind}/${f.file.id}`}
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('outputs.kind'), key: 'kind', render: (_: unknown, f) => <KindCell kind={f.kind} /> },
          {
            title: t('outputs.file'),
            key: 'file',
            render: (_: unknown, f) => (
              <div>
                <div>{f.file.title ?? f.file.reference ?? '—'}</div>
                {f.file.reference && f.file.title ? <Typography.Text type="secondary">{f.file.reference}</Typography.Text> : null}
              </div>
            ),
          },
          { title: t('outputs.legalEntity'), key: 'le', render: (_: unknown, f) => <LegalEntityLabel id={f.file.legalEntityId} /> },
          { title: t('outputs.period'), key: 'period', render: (_: unknown, f) => formatDate(f.file.period) },
          {
            title: t('outputs.status'),
            key: 'status',
            render: (_: unknown, f) => <StatusTag status={f.file.status} labels={f.file.status ? { [f.file.status]: t(`fileStatus.${f.file.status}`, { defaultValue: f.file.status }) } : undefined} />,
          },
          { title: t('outputs.generatedAt'), key: 'gen', render: (_: unknown, f) => formatDateTime(f.file.generatedAt) },
          { title: t('outputs.rows'), key: 'rows', align: 'right', render: (_: unknown, f) => f.file.rowCount ?? '—' },
          {
            title: t('outputs.downloads'),
            key: 'downloads',
            render: (_: unknown, f) =>
              f.downloads > 0 ? (
                <Tooltip title={t('outputs.lastDownload', { at: formatDateTime(f.lastDownloadedAt) })}>
                  <span>{f.downloads}</span>
                </Tooltip>
              ) : (
                0
              ),
          },
          {
            title: t('outputs.uploaded'),
            key: 'uploaded',
            render: (_: unknown, f) =>
              f.uploadedOn ? (
                <div>
                  <Tag color="green">{t('outputs.uploadedOn', { date: formatDate(f.uploadedOn) })}</Tag>
                  {f.uploadReference ? <Typography.Text type="secondary">{f.uploadReference}</Typography.Text> : null}
                </div>
              ) : f.file.uploadedAt ? (
                <Tag color="green">{t('outputs.uploadedOn', { date: formatDate(f.file.uploadedAt) })}</Tag>
              ) : (
                <Typography.Text type="secondary">{t('outputs.notUploaded')}</Typography.Text>
              ),
          },
          {
            title: t('outputs.actions'),
            key: 'actions',
            fixed: 'right',
            render: (_: unknown, f) => (
              <Space size={4} wrap>
                <Button
                  size="small"
                  icon={f.kind.stepUp ? <LockOutlined /> : <DownloadOutlined />}
                  loading={download.isPending && download.variables?.id === f.file.id}
                  onClick={() => void onDownload(f)}
                >
                  {t('outputs.download')}
                </Button>
                {f.kind.uploadTarget && !f.uploadedOn && !f.file.uploadedAt ? (
                  <PermissionGate anyOf={P.OUTPUT_FILE_UPDATE}>
                    <Button size="small" icon={<CloudUploadOutlined />} onClick={() => setMarking(f)}>
                      {t(`outputs.mark.${f.kind.uploadTarget}`, { defaultValue: t('outputs.mark.default') })}
                    </Button>
                  </PermissionGate>
                ) : null}
                <Button size="small" type="text" icon={<HistoryOutlined />} aria-label={t('outputs.history')} onClick={() => setHistory(f)} />
              </Space>
            ),
          },
        ]}
      />
      {blocked?.kind === 'step-up' ? <StepUpModal file={blocked.file} onClose={() => setBlocked(null)} /> : null}
      {blocked?.kind === 'xml' ? (
        <Modal open width={820} title={t('outputs.xmlInvalidTitle', { form: blocked.formCode ?? '' })} footer={null} onCancel={() => setBlocked(null)}>
          <Typography.Paragraph>{t('outputs.xmlInvalidHint')}</Typography.Paragraph>
          <ProblemList problems={blocked.problems} version={blocked.version} />
        </Modal>
      ) : null}
      {marking ? <MarkUploadedModal file={marking} onClose={() => setMarking(null)} /> : null}
      {history ? <HistoryPanel file={history} onClose={() => setHistory(null)} /> : null}
    </div>
  );
}

function KindCell({ kind }: { kind: OutputKind }) {
  const { t } = useTranslation(FILES_NS);
  const pick = useBilingual();
  return (
    <Space size={4} wrap>
      <span>{pick(kind.nameVi, kind.nameEn, kind.code)}</span>
      {kind.stepUp ? (
        <Tooltip title={t('outputs.stepUpHint')}>
          <Tag icon={<LockOutlined />} color="gold">
            {t('outputs.stepUp')}
          </Tag>
        </Tooltip>
      ) : null}
      {kind.formCode ? <Tag color="blue">{t('outputs.xsdChecked', { form: kind.formCode })}</Tag> : null}
    </Space>
  );
}

/** 403 `step-up-required`: the user authenticates again (MFA) and comes back to the centre to retry. */
function StepUpModal({ file, onClose }: { file: FileView; onClose: () => void }) {
  const { t } = useTranslation(FILES_NS);
  const pick = useBilingual();
  return (
    <Modal
      open
      title={t('outputs.stepUpTitle')}
      okText={t('outputs.reauthenticate')}
      onOk={() => reauthenticate()}
      onCancel={onClose}
    >
      <Alert type="warning" showIcon icon={<LockOutlined />} message={t('outputs.stepUpMessage', { kind: pick(file.kind.nameVi, file.kind.nameEn, file.kind.code) })} />
    </Modal>
  );
}

function MarkUploadedModal({ file, onClose }: { file: FileView; onClose: () => void }) {
  const { t } = useTranslation(FILES_NS);
  const fb = useFeedback();
  const mark = useMarkUploaded();
  const [form] = Form.useForm<{ uploadedOn: Dayjs; reference?: string }>();
  const target = file.kind.uploadTarget ?? 'default';
  return (
    <Modal
      open
      title={t(`outputs.mark.${target}`, { defaultValue: t('outputs.mark.default') })}
      okText={t('outputs.markConfirm')}
      okButtonProps={{ loading: mark.isPending }}
      onCancel={onClose}
      onOk={async () => {
        let v: { uploadedOn: Dayjs; reference?: string };
        try {
          v = await form.validateFields();
        } catch {
          return;
        }
        try {
          await mark.mutateAsync({
            kind: file.file.kind,
            id: file.file.id,
            body: { uploadedOn: v.uploadedOn.format('YYYY-MM-DD') as ISODate, reference: v.reference?.trim() || null },
          });
          fb.done(t('outputs.marked'));
          onClose();
        } catch {
          // shown in the modal
        }
      }}
    >
      <Typography.Paragraph type="secondary">{t('outputs.markHint')}</Typography.Paragraph>
      {mark.error ? <ProblemAlert error={mark.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ uploadedOn: dayjs() }}>
        <Form.Item name="uploadedOn" label={t('outputs.uploadedOnLabel')} rules={[{ required: true, message: t('outputs.uploadedOnRequired') }]}>
          <DatePicker format={DATE_FORMAT} allowClear={false} disabledDate={(d) => d.isAfter(dayjs(), 'day')} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="reference" label={t(`outputs.reference.${target}`, { defaultValue: t('outputs.reference.default') })} rules={[{ max: 200 }]}>
          <Input maxLength={200} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function HistoryPanel({ file, onClose }: { file: FileView; onClose: () => void }) {
  const { t } = useTranslation(FILES_NS);
  const { t: tc } = useTranslation();
  const pick = useBilingual();
  return (
    <Drawer open width={760} title={t('outputs.historyTitle', { file: file.file.title ?? file.file.reference ?? pick(file.kind.nameVi, file.kind.nameEn) })} onClose={onClose}>
      {file.file.sha256 ? (
        <Typography.Paragraph>
          {t('outputs.generatedSha')} <Typography.Text code copyable>{file.file.sha256}</Typography.Text>
        </Typography.Paragraph>
      ) : null}
      <DataTable<OutputEvent & { __i: number }>
        rowKey="__i"
        size="small"
        data={file.history.map((e, i) => ({ ...e, __i: i }))}
        columns={[
          { title: t('event.at'), dataIndex: 'at', render: (v: string) => formatDateTime(v) },
          { title: t('event.action'), dataIndex: 'action', render: (a: string) => <Tag>{t(`event.actionValue.${a}`, { defaultValue: a })}</Tag> },
          {
            title: t('event.details'),
            key: 'details',
            render: (_: unknown, e) => (
              <Space direction="vertical" size={0}>
                {e.fileName ? <span>{e.fileName}</span> : null}
                {e.uploadedOn ? <span>{t('event.uploadedOn', { date: formatDate(e.uploadedOn), target: t(`target.${e.uploadTarget}`, { defaultValue: e.uploadTarget ?? '' }) })}</span> : null}
                {e.reference ? <span>{t('event.reference', { reference: e.reference })}</span> : null}
                {e.templateVersion ? <span>{t('event.templateVersion', { version: e.templateVersion })}</span> : null}
                {e.sha256 ? (
                  <Typography.Text type="secondary" code title={e.sha256}>
                    {e.sha256.slice(0, 12)}…
                  </Typography.Text>
                ) : null}
              </Space>
            ),
          },
          { title: t('event.stepUp'), dataIndex: 'stepUp', render: (s: boolean) => (s ? tc('common.yes') : tc('common.no')) },
          { title: t('event.actor'), dataIndex: 'actorId', render: (a?: string | null) => (a ? <span title={a}>{a.slice(0, 8)}</span> : '—') },
        ]}
      />
    </Drawer>
  );
}
