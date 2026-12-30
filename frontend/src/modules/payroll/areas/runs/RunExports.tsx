import { useState } from 'react';
import { Button, Dropdown, Form, InputNumber, Modal, Typography } from 'antd';
import { DownOutlined, FileExcelOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useFeedback } from '@/shared/components';
import { downloadTo } from '../../common';
import { registerApi, type Run } from './api';
import { RUNS_NS } from './i18n';

/**
 * Excel exports of a calculated run (US-PAY-035, BR-PAY-075): the payroll register with the signature block and the
 * summaries by legal entity / department / cost centre, and the variance report against the previous approved run of
 * the pay group with a highlight threshold (empty = the run exception setting). Shown only when the caller sees the
 * amounts (the server refuses masked pay with 403 `pay-masked`).
 */
export function RunExports({ run }: { run: Run }) {
  const { t: tr, i18n } = useTranslation(RUNS_NS);
  const fb = useFeedback();
  const [busy, setBusy] = useState(false);
  const [variance, setVariance] = useState(false);
  const lang = i18n.language?.startsWith('en') ? 'en' : undefined;

  const download = async (path: string, fallback: string, params: Record<string, string | undefined>) => {
    setBusy(true);
    try {
      await downloadTo(path, fallback, { ...params, lang });
      return true;
    } catch (e) {
      fb.failed(e);
      return false;
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <Dropdown
        trigger={['click']}
        menu={{
          items: [
            { key: 'register', label: tr('export.register') },
            { key: 'variance', label: tr('export.variance') },
          ],
          onClick: ({ key }) => {
            if (key === 'register') void download(registerApi.registerPath(run.id), `payroll-register-${run.runNo}.xlsx`, {});
            else setVariance(true);
          },
        }}
      >
        <Button icon={<FileExcelOutlined />} loading={busy}>
          {tr('export.button')} <DownOutlined />
        </Button>
      </Dropdown>
      {variance ? <VarianceModal run={run} busy={busy} onClose={() => setVariance(false)} download={download} /> : null}
    </>
  );
}

function VarianceModal({
  run,
  busy,
  onClose,
  download,
}: {
  run: Run;
  busy: boolean;
  onClose: () => void;
  download: (path: string, fallback: string, params: Record<string, string | undefined>) => Promise<boolean>;
}) {
  const { t: tr } = useTranslation(RUNS_NS);
  const [form] = Form.useForm<{ thresholdPct?: number | null }>();
  return (
    <Modal
      open
      title={tr('export.varianceTitle')}
      okText={tr('export.download')}
      okButtonProps={{ loading: busy }}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        const ok = await download(registerApi.variancePath(run.id), `payroll-variance-${run.runNo}.xlsx`, {
          thresholdPct: v.thresholdPct == null ? undefined : String(v.thresholdPct),
        });
        if (ok) onClose();
      }}
    >
      <Typography.Paragraph type="secondary">{tr('export.varianceHint')}</Typography.Paragraph>
      <Form form={form} layout="vertical">
        <Form.Item name="thresholdPct" label={tr('export.threshold')}>
          <InputNumber min={0} max={1000} step={5} addonAfter="%" style={{ width: 200 }} placeholder={tr('export.thresholdDefault')} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
