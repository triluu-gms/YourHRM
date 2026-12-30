import { useState } from 'react';
import { Alert, Button, Card, Drawer, Form, Input, Radio, Space, Typography } from 'antd';
import { FilePdfOutlined, LockOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ConfirmButton, DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import { openLink, PAY_NS, runMonth } from '../../common';
import type { Payslip } from '../payslips/api';
import { PayslipContentView } from '../payslips/PayslipContentView';
import { CHANNELS, PASSWORD_MIN_LENGTH, type PayslipPreference } from './api';
import { useMyPayslip, useMyPayslips, usePayslipPdf, usePreference, useResetPassword, useSetChannel, useSetPassword } from './queries';
import { EmploymentBar, useEssEmployment } from './shared';
import { isStandalone } from '@/shared/pwa';
import { isStepUpRequired, returnHere, stepUp, StepUpProblem } from './StepUp';
import { PAY_ESS_NS } from './i18n';

/**
 * "Open my payslips again with step-up" (BR-SAAS-077 on the PWA, SAAS-P2C-12): the backend answers 403
 * `step-up-required` to the list, a payslip or its PDF until the session has a fresh strong authentication.
 */
function PayslipStepUp({ returnTo }: { returnTo?: string }) {
  const { t } = useTranslation(PAY_ESS_NS);
  return (
    <Alert
      type="warning"
      showIcon
      icon={<LockOutlined />}
      style={{ marginBottom: 12 }}
      message={t('payslips.stepUpTitle')}
      description={t('payslips.stepUpMessage')}
      action={
        <Button size="small" type="primary" onClick={() => stepUp(returnTo)}>
          {t('stepUp.action')}
        </Button>
      }
    />
  );
}

/** "My payslips" (US-PAY-094/095): published payslips, their content and PDF, and the PDF password / delivery channel. */
export function MyPayslipsPage() {
  const { t } = useTranslation(PAY_ESS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const choice = useEssEmployment();
  const list = useMyPayslips(choice.employmentId);
  const pdf = usePayslipPdf();
  const [open, setOpen] = useState<UUID | null>(null);
  const [pdfStepUp, setPdfStepUp] = useState(false);
  const listStepUp = isStepUpRequired(list.error);
  const rows = [...(list.data ?? [])].sort((a, b) => b.periodMonth.localeCompare(a.periodMonth) || b.runNo.localeCompare(a.runNo));

  const openPdf = async (id: UUID) => {
    try {
      setPdfStepUp(false);
      openLink(await pdf.mutateAsync(id));
    } catch (e) {
      if (isStepUpRequired(e)) setPdfStepUp(true);
      else fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('payslips.title')} subTitle={t('payslips.subTitle')} extra={<EmploymentBar choice={choice} />} />
      {isStandalone() ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('payslips.screenshotNotice')} /> : null}
      {choice.employmentId ? <PreferenceCard employmentId={choice.employmentId} /> : null}
      {listStepUp || pdfStepUp ? <PayslipStepUp /> : null}
      {choice.employmentId && !listStepUp ? (
        <DataTable<Payslip>
          data={rows}
          isLoading={list.isLoading}
          error={list.error}
          locale={{ emptyText: t('payslips.empty') }}
          columns={[
            {
              title: t('field.month'),
              dataIndex: 'periodMonth',
              render: (d: string, p) => (
                <Button type="link" style={{ padding: 0 }} onClick={() => setOpen(p.id)}>
                  {runMonth(d)}
                </Button>
              ),
            },
            { title: t('field.runType'), dataIndex: 'runType', render: (r: string) => tp(`runType.${r}`, { defaultValue: r }) },
            { title: t('field.payDate'), dataIndex: 'payDate', render: (d?: string | null) => formatDate(d ?? null) },
            { title: t('field.net'), key: 'net', align: 'right', render: (_, p) => formatMoney(p.netAmount ?? p.content?.totals.net ?? null) },
            {
              title: t('field.state'),
              key: 'state',
              render: (_, p) =>
                p.runReversed ? (
                  <Typography.Text type="danger">{t('payslips.reversed')}</Typography.Text>
                ) : p.status === 'SUPERSEDED' ? (
                  <Typography.Text type="secondary">{t('payslips.superseded')}</Typography.Text>
                ) : null,
            },
            {
              title: '',
              key: 'pdf',
              align: 'right',
              render: (_, p) =>
                p.documentId ? (
                  <Button size="small" icon={<FilePdfOutlined />} onClick={() => void openPdf(p.id)}>
                    PDF
                  </Button>
                ) : null,
            },
          ]}
        />
      ) : null}
      {open ? <PayslipView id={open} onClose={() => setOpen(null)} /> : null}
    </div>
  );
}

function PayslipView({ id, onClose }: { id: UUID; onClose: () => void }) {
  const { t } = useTranslation(PAY_ESS_NS);
  const q = useMyPayslip(id);
  return (
    <Drawer open width={960} onClose={onClose} title={q.data ? t('payslips.viewTitle', { month: runMonth(q.data.periodMonth) }) : t('payslips.title')}>
      {isStepUpRequired(q.error) ? <PayslipStepUp returnTo={returnHere()} /> : q.error ? <ProblemAlert error={q.error} /> : null}
      {q.data?.runReversed ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('payslips.reversedNotice')} /> : null}
      {q.data ? <PayslipContentView content={q.data.content} /> : null}
    </Drawer>
  );
}

function PreferenceCard({ employmentId }: { employmentId: UUID }) {
  const { t } = useTranslation(PAY_ESS_NS);
  const fb = useFeedback();
  const q = usePreference(employmentId);
  const channel = useSetChannel();
  const reset = useResetPassword();
  // back from a step-up login started by the password form: open it again (BR-PAY-102)
  const [setting, setSetting] = useState(() => new URLSearchParams(window.location.search).get('payslipPassword') === 'set');
  const [resetError, setResetError] = useState<unknown>(null);
  const p: PayslipPreference | undefined = q.data;
  if (q.error) return <ProblemAlert error={q.error} style={{ marginBottom: 12 }} />;
  if (!p) return null;
  return (
    <Card size="small" title={t('preference.title')} style={{ marginBottom: 16 }}>
      <Space direction="vertical" style={{ width: '100%' }}>
        <Space wrap>
          <Typography.Text>{t('preference.channel')}</Typography.Text>
          <Radio.Group
            aria-label={t('preference.channel')}
            value={p.channel}
            onChange={async (e) => {
              try {
                await channel.mutateAsync({ employmentId, channel: e.target.value as string });
                fb.saved();
              } catch (err) {
                fb.failed(err);
              }
            }}
            options={CHANNELS.map((c) => ({ value: c, label: t(`channel.${c}`) }))}
          />
        </Space>
        <Space wrap>
          <LockOutlined />
          <Typography.Text>
            {p.passwordSet ? t('preference.passwordSet', { at: formatDateTime(p.passwordSetAt ?? null) }) : t('preference.passwordNotSet')}
          </Typography.Text>
          <Button size="small" onClick={() => setSetting(true)}>
            {p.passwordSet ? t('preference.change') : t('preference.set')}
          </Button>
          {p.passwordSet ? (
            <ConfirmButton
              size="small"
              danger
              title={t('preference.resetConfirm')}
              onConfirm={async () => {
                setResetError(null);
                try {
                  await reset.mutateAsync(employmentId);
                  fb.done(t('preference.resetDone'));
                } catch (e) {
                  if (isStepUpRequired(e)) setResetError(e);
                  else fb.failed(e);
                }
              }}
            >
              {t('preference.reset')}
            </ConfirmButton>
          ) : null}
        </Space>
        {resetError ? <StepUpProblem error={resetError} /> : null}
        {setting ? <PasswordForm employmentId={employmentId} onDone={() => setSetting(false)} /> : null}
      </Space>
    </Card>
  );
}

/** The new PDF password, typed twice; it is sent once and never kept in the page state after saving. */
function PasswordForm({ employmentId, onDone }: { employmentId: UUID; onDone: () => void }) {
  const { t } = useTranslation(PAY_ESS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ password: string; confirm: string }>();
  const save = useSetPassword();
  const submit = async () => {
    let v: { password: string; confirm: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({ employmentId, password: v.password });
      form.resetFields();
      fb.saved();
      onDone();
    } catch {
      // shown below
    }
  };
  return (
    <Form form={form} layout="vertical" style={{ maxWidth: 420 }} autoComplete="off">
      <Typography.Paragraph type="secondary">{t('preference.rules', { min: PASSWORD_MIN_LENGTH })}</Typography.Paragraph>
      <Form.Item name="password" label={t('preference.newPassword')} rules={[{ required: true, min: PASSWORD_MIN_LENGTH, message: t('preference.tooShort', { min: PASSWORD_MIN_LENGTH }) }]}>
        <Input.Password autoComplete="new-password" />
      </Form.Item>
      <Form.Item
        name="confirm"
        label={t('preference.confirmPassword')}
        dependencies={['password']}
        rules={[
          { required: true, message: t('preference.confirmRequired') },
          ({ getFieldValue }) => ({
            validator: (_, v: string) => (!v || v === getFieldValue('password') ? Promise.resolve() : Promise.reject(new Error(t('preference.mismatch')))),
          }),
        ]}
      >
        <Input.Password autoComplete="new-password" />
      </Form.Item>
      {save.error ? <StepUpProblem error={save.error} returnTo={returnHere({ payslipPassword: 'set' })} style={{ marginBottom: 12 }} /> : null}
      <Space>
        <Button onClick={onDone}>{t('preference.cancel')}</Button>
        <Button type="primary" loading={save.isPending} onClick={() => void submit()}>
          {t('preference.save')}
        </Button>
      </Space>
    </Form>
  );
}
