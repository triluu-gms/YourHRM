import { useState } from 'react';
import { Alert, Button, Card, Collapse, Drawer, Empty, Form, Input, InputNumber, Modal, Radio, Space, Tag, Tooltip, Typography } from 'antd';
import { ExperimentOutlined, SafetyCertificateOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { PayrollPermissions as P } from '../../permissions';
import { DECISIONS, publishable, VERDICTS, type DatedValue, type GoldenFinding, type Verification } from './api';
import { useLatestVerification, useSignOffGolden, useVerifyDraft } from './queries';
import { GOLIVE_NS } from './i18n';

const VERDICT_COLOR: Record<string, string> = { FAIL: 'red', AFFECTED: 'orange', DISPUTED_RAN: 'purple', PASS: 'green', PENDING: 'default', SKIPPED_KERNEL: 'default' };

const EXAMPLE = JSON.stringify(
  { 'SI.BASE_SALARY_REF': [{ from: '2027-01-01', value: 2530000 }], 'PIT.FAMILY_DEDUCTION.SELF': [{ from: null, value: 15500000 }] },
  null,
  2,
);

/**
 * Golden pack verification of a draft legal pack (US-PAY-120, NFR-PAY-008): run the payroll golden scenarios against
 * the draft values, read the findings, and have a payroll consultant sign the result off. The pack is publishable
 * for payroll only when the latest verification is current, not blocking and approved.
 */
export function GoldenPackPage() {
  const { t } = useTranslation(GOLIVE_NS);
  const [input, setInput] = useState<number | null>(null);
  const [version, setVersion] = useState<number | undefined>();
  const [verifying, setVerifying] = useState(false);
  const q = useLatestVerification(version);
  return (
    <div>
      <PageHeader
        title={t('golden.title')}
        subTitle={t('golden.subTitle')}
        extra={
          <Button type="primary" icon={<ExperimentOutlined />} onClick={() => setVerifying(true)}>
            {t('golden.verify')}
          </Button>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <InputNumber<number>
          aria-label={t('golden.version')}
          placeholder={t('golden.version')}
          min={1}
          precision={0}
          style={{ width: 200 }}
          value={input}
          onChange={setInput}
          onPressEnter={() => input != null && setVersion(input)}
        />
        <Button disabled={input == null} onClick={() => input != null && setVersion(input)}>
          {t('golden.open')}
        </Button>
      </Space>
      {version == null ? (
        <Empty description={t('golden.pickVersion')} />
      ) : q.error ? (
        <ProblemAlert error={q.error} />
      ) : q.isLoading ? (
        <DataTable data={[]} isLoading />
      ) : q.data ? (
        <VerificationView v={q.data} />
      ) : (
        <Empty description={t('golden.notVerified', { version })} />
      )}
      {verifying ? (
        <VerifyDrawer
          initialVersion={version ?? input ?? undefined}
          onClose={() => setVerifying(false)}
          onDone={(v) => {
            setInput(v);
            setVersion(v);
          }}
        />
      ) : null}
    </div>
  );
}

function StatusAlert({ v }: { v: Verification }) {
  const { t } = useTranslation(GOLIVE_NS);
  if (publishable(v)) return <Alert type="success" showIcon message={t('golden.publishable')} />;
  if (!v.current) return <Alert type="warning" showIcon message={t('golden.stale')} />;
  if (v.blocking) return <Alert type="error" showIcon message={t('golden.blocking')} />;
  if (v.signoff?.decision === 'REJECTED') return <Alert type="error" showIcon message={t('golden.rejected')} />;
  return <Alert type="info" showIcon message={t('golden.awaiting')} />;
}

export function VerificationView({ v }: { v: Verification }) {
  const { t } = useTranslation(GOLIVE_NS);
  const { t: tc } = useTranslation();
  const [signing, setSigning] = useState(false);
  const findings = [...v.findings].sort((a, b) => Number(b.blocking) - Number(a.blocking) || VERDICTS.indexOf(a.verdict as never) - VERDICTS.indexOf(b.verdict as never));
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <StatusAlert v={v} />
      <Card
        size="small"
        extra={
          !v.signoff ? (
            <PermissionGate anyOf={P.GOLDEN_SIGNOFF}>
              <Button type="primary" icon={<SafetyCertificateOutlined />} onClick={() => setSigning(true)}>
                {t('golden.signOff')}
              </Button>
            </PermissionGate>
          ) : null
        }
      >
        <DescriptionList
          items={[
            { label: t('golden.version'), value: v.legalPackVersion },
            { label: t('golden.goldenPackVersion'), value: v.goldenPackVersion },
            { label: t('golden.kernelVersion'), value: v.kernelVersion },
            { label: t('golden.deterministic'), value: v.deterministic ? tc('common.yes') : <Tag color="red">{tc('common.no')}</Tag> },
            { label: t('golden.verifiedAt'), value: formatDateTime(v.verifiedAt) },
            { label: t('golden.reportHash'), value: <Typography.Text code>{v.reportSha256.slice(0, 16)}</Typography.Text> },
            {
              label: t('golden.counts'),
              span: 3,
              value: (
                <Space size={[4, 4]} wrap>
                  {VERDICTS.filter((k) => v.counts[k]).map((k) => (
                    <Tag key={k} color={VERDICT_COLOR[k]}>
                      {t(`golden.verdict.${k}`)}: {v.counts[k]}
                    </Tag>
                  ))}
                </Space>
              ),
            },
            {
              label: t('golden.signoff'),
              span: 3,
              hideEmpty: true,
              value: v.signoff ? (
                <span>
                  <Tag color={v.signoff.decision === 'APPROVED' ? 'green' : 'red'}>
                    {t(`golden.decisionValue.${v.signoff.decision}`, { defaultValue: v.signoff.decision })}
                  </Tag>
                  {v.signoff.consultant} · {formatDateTime(v.signoff.signedAt)}
                  {v.signoff.note ? <Typography.Paragraph style={{ margin: '4px 0 0' }}>{v.signoff.note}</Typography.Paragraph> : null}
                </span>
              ) : null,
            },
          ]}
        />
      </Card>
      <Card size="small" title={t('golden.findings')}>
        <DataTable<GoldenFinding>
          rowKey="scenarioId"
          data={findings}
          size="small"
          locale={{ emptyText: t('golden.noFindings') }}
          expandable={{
            rowExpandable: (f) => f.differences.length > 0 || f.legalChanged.length > 0 || !!f.error,
            expandedRowRender: (f) => <FindingDetail f={f} />,
          }}
          columns={[
            { title: t('golden.scenario'), dataIndex: 'scenarioId', render: (s: string) => <code>{s}</code> },
            { title: t('golden.area'), dataIndex: 'area' },
            { title: t('golden.scenarioTitle'), dataIndex: 'title' },
            {
              title: t('golden.verdictLabel'),
              dataIndex: 'verdict',
              render: (vd: string, f) => (
                <Space size={4}>
                  <Tag color={VERDICT_COLOR[vd]}>{t(`golden.verdict.${vd}`, { defaultValue: vd })}</Tag>
                  {f.blocking ? <Tag color="red">{t('golden.blockingTag')}</Tag> : null}
                </Space>
              ),
            },
          ]}
        />
      </Card>
      {v.report ? (
        <Collapse
          size="small"
          items={[
            {
              key: 'report',
              label: t('golden.report'),
              children: <pre style={{ maxHeight: 400, overflow: 'auto', margin: 0, fontSize: 12 }}>{v.report}</pre>,
            },
          ]}
        />
      ) : null}
      {signing ? <SignOffModal v={v} onClose={() => setSigning(false)} /> : null}
    </Space>
  );
}

function FindingDetail({ f }: { f: GoldenFinding }) {
  const { t } = useTranslation(GOLIVE_NS);
  const list = (title: string, items: string[]) =>
    items.length > 0 ? (
      <div style={{ marginBottom: 8 }}>
        <Typography.Text strong>{title}</Typography.Text>
        <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
          {items.map((x) => (
            <li key={x}>
              <code>{x}</code>
            </li>
          ))}
        </ul>
      </div>
    ) : null;
  return (
    <div>
      {f.error ? <Alert type="error" showIcon style={{ marginBottom: 8 }} message={`${t('golden.error')}: ${f.error}`} /> : null}
      {list(t('golden.differences'), f.differences)}
      {list(t('golden.legalChanged'), f.legalChanged)}
    </div>
  );
}

interface SignValues {
  decision: string;
  consultant: string;
  note?: string;
}

function SignOffModal({ v, onClose }: { v: Verification; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<SignValues>();
  const sign = useSignOffGolden(v.legalPackVersion);
  const cannotApprove = v.blocking || !v.current;
  const affected = (v.counts.AFFECTED ?? 0) > 0;
  const decision = Form.useWatch('decision', form);
  const submit = async () => {
    let x: SignValues;
    try {
      x = await form.validateFields();
    } catch {
      return;
    }
    try {
      await sign.mutateAsync({ decision: x.decision, consultant: x.consultant.trim(), note: x.note?.trim() || null });
      fb.done(t('golden.signedDone'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal
      open
      title={t('golden.signOffTitle', { version: v.legalPackVersion })}
      okText={t('golden.signOff')}
      onOk={() => void submit()}
      confirmLoading={sign.isPending}
      onCancel={onClose}
    >
      {sign.error ? <ProblemAlert error={sign.error} style={{ marginBottom: 12 }} /> : null}
      <Form<SignValues> form={form} layout="vertical" initialValues={{ decision: cannotApprove ? 'REJECTED' : 'APPROVED' }}>
        <Form.Item name="decision" label={t('golden.decision')} extra={cannotApprove ? t('golden.approveDisabled') : undefined}>
          <Radio.Group>
            {DECISIONS.map((d) => (
              <Radio key={d} value={d} disabled={d === 'APPROVED' && cannotApprove}>
                {t(`golden.decisionValue.${d}`)}
              </Radio>
            ))}
          </Radio.Group>
        </Form.Item>
        <Form.Item name="consultant" label={t('golden.consultant')} rules={[{ required: true, whitespace: true, message: t('golden.consultantRequired') }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item
          name="note"
          label={t('field.note')}
          rules={decision === 'APPROVED' && affected ? [{ required: true, whitespace: true, message: t('golden.noteRequired') }] : []}
        >
          <Input.TextArea rows={3} maxLength={2000} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** Parses the draft values: an object of parameter keys to lists of `{from, value}`; null when malformed. */
export function parseDraft(text: string): Record<string, DatedValue[]> | null {
  let raw: unknown;
  try {
    raw = JSON.parse(text);
  } catch {
    return null;
  }
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const entries = Object.entries(raw as Record<string, unknown>);
  if (entries.length === 0) return null;
  const ok = entries.every(
    ([, list]) =>
      Array.isArray(list) &&
      list.every((d) => d && typeof d === 'object' && 'value' in d && (d.from == null || (typeof d.from === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(d.from)))),
  );
  return ok ? (raw as Record<string, DatedValue[]>) : null;
}

function VerifyDrawer({ initialVersion, onClose, onDone }: { initialVersion?: number; onClose: () => void; onDone: (version: number) => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const [form] = Form.useForm<{ legalPackVersion: number; values: string }>();
  const verify = useVerifyDraft();
  const submit = async () => {
    let x: { legalPackVersion: number; values: string };
    try {
      x = await form.validateFields();
    } catch {
      return;
    }
    try {
      const v = await verify.mutateAsync({ legalPackVersion: x.legalPackVersion, values: parseDraft(x.values) as Record<string, DatedValue[]> });
      fb.done(t('golden.verified'));
      onDone(v.legalPackVersion);
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <Drawer
      open
      width={720}
      title={t('golden.verifyTitle')}
      onClose={onClose}
      extra={
        <Space>
          <Button onClick={onClose}>{tc('action.cancel')}</Button>
          <Button type="primary" loading={verify.isPending} onClick={() => void submit()}>
            {t('golden.verify')}
          </Button>
        </Space>
      }
    >
      {verify.error ? <ProblemAlert error={verify.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ legalPackVersion: initialVersion }}>
        <Form.Item name="legalPackVersion" label={t('golden.version')} rules={[{ required: true, message: t('golden.versionRequired') }]}>
          <InputNumber<number> min={1} precision={0} style={{ width: 200 }} />
        </Form.Item>
        <Form.Item
          name="values"
          label={t('golden.values')}
          extra={
            <span>
              {t('golden.valuesHint')}{' '}
              <Tooltip title={<pre style={{ margin: 0, fontSize: 11 }}>{EXAMPLE}</pre>}>
                <Typography.Link onClick={() => form.setFieldValue('values', EXAMPLE)}>{t('golden.example')}</Typography.Link>
              </Tooltip>
            </span>
          }
          rules={[
            { required: true, whitespace: true, message: t('golden.valuesRequired') },
            { validator: (_, s?: string) => (!s?.trim() || parseDraft(s) ? Promise.resolve() : Promise.reject(new Error(t('golden.valuesInvalid')))) },
          ]}
        >
          <Input.TextArea rows={18} spellCheck={false} style={{ fontFamily: 'monospace', fontSize: 13 }} />
        </Form.Item>
      </Form>
    </Drawer>
  );
}
