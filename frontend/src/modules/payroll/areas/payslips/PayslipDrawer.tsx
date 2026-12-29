import { Button, Drawer, Space, Switch, Table, Tag, Typography } from 'antd';
import { FilePdfOutlined, RedoOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { openLink } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { Delivery } from './api';
import { useDeliveries, useNeedsPrint, usePayslip, usePayslipPdf, useResend } from './queries';
import { PayslipContentView } from './PayslipContentView';
import { PayslipStatusTag, ReversedTag } from './components';
import { PAYSLIPS_NS } from './i18n';

/** One payslip for C&B: the content, its PDF, the delivery attempts (US-PAY-096), resend and the print flag. */
export function PayslipDrawer({ id, onClose }: { id: UUID; onClose: () => void }) {
  const { t } = useTranslation(PAYSLIPS_NS);
  const fb = useFeedback();
  const q = usePayslip(id);
  const deliveries = useDeliveries(id);
  const resend = useResend();
  const mark = useNeedsPrint();
  const pdf = usePayslipPdf();
  const canSend = usePermission(P.PAYSLIP_SEND);
  const canPrint = usePermission(P.PAYSLIP_PRINT);
  const p = q.data;

  const openPdf = async () => {
    try {
      openLink(await pdf.mutateAsync(id));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Drawer
      open
      width={980}
      onClose={onClose}
      title={
        p ? (
          <Space>
            {`${p.employeeNo} – ${p.fullName}`}
            <PayslipStatusTag status={p.status} />
            <ReversedTag reversed={p.runReversed} />
          </Space>
        ) : (
          t('drawer.title')
        )
      }
      extra={
        p ? (
          <Space>
            {p.documentId ? (
              <Button icon={<FilePdfOutlined />} loading={pdf.isPending} onClick={() => void openPdf()}>
                {t('action.pdf')}
              </Button>
            ) : null}
            {canSend && p.status === 'PUBLISHED' ? (
              <ConfirmButton
                icon={<RedoOutlined />}
                title={t('action.resendConfirm')}
                loading={resend.isPending}
                onConfirm={async () => {
                  try {
                    await resend.mutateAsync(id);
                    fb.done(t('action.resendDone'));
                  } catch (e) {
                    fb.failed(e);
                  }
                }}
              >
                {t('action.resend')}
              </ConfirmButton>
            ) : null}
          </Space>
        ) : null
      }
    >
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {p ? (
        <>
          {canPrint && (p.status === 'PENDING' || p.status === 'PUBLISHED') ? (
            <Space style={{ marginBottom: 12 }}>
              <Switch
                aria-label={t('field.needsPrint')}
                checked={p.needsPrint}
                loading={mark.isPending}
                onChange={async (checked) => {
                  try {
                    await mark.mutateAsync({ id, needsPrint: checked });
                    fb.saved();
                  } catch (e) {
                    fb.failed(e);
                  }
                }}
              />
              <span>{t('field.needsPrint')}</span>
              {p.printedAt ? <Typography.Text type="secondary">{t('drawer.printedAt', { at: formatDateTime(p.printedAt) })}</Typography.Text> : null}
            </Space>
          ) : null}
          <PayslipContentView content={p.content} />
          <Typography.Title level={5}>{t('drawer.deliveries')}</Typography.Title>
          <Table<Delivery>
            size="small"
            rowKey="id"
            pagination={false}
            loading={deliveries.isLoading}
            dataSource={deliveries.data ?? []}
            locale={{ emptyText: t('drawer.noDeliveries') }}
            columns={[
              { title: '#', dataIndex: 'attemptNo', width: 50 },
              { title: t('field.channel'), dataIndex: 'channel', render: (c: string) => <Tag>{t(`channel.${c}`, { defaultValue: c })}</Tag> },
              { title: t('field.deliveryStatus'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={{ [s]: t(`deliveryStatus.${s}`, { defaultValue: s }) }} /> },
              { title: t('field.sentAt'), dataIndex: 'sentAt', render: (v?: string | null) => (v ? formatDateTime(v) : '') },
              { title: t('field.error'), dataIndex: 'errorCode', render: (v?: string | null) => (v ? t(`deliveryError.${v}`, { defaultValue: v }) : '') },
              { title: t('field.createdAt'), dataIndex: 'createdAt', render: (v: string) => formatDateTime(v) },
            ]}
          />
          {deliveries.error ? <ProblemAlert error={deliveries.error} /> : null}
        </>
      ) : null}
    </Drawer>
  );
}
