import { useState } from 'react';
import { Alert, Button, DatePicker, Descriptions, Form, Input, Modal, Select, Typography } from 'antd';
import { SettingOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { ISODate } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { ISO_DATE } from '@/shared/format';
import { StatutoryBar, useStatutoryChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { PIT_RETRO_MODES, statutory2Api as api, type PitRetroRecalc, type PitRetroSetting } from './api';
import { usePitRetroReport, usePitRetroSettings, useS2Mutation } from './queries';
import { money, monthLabel, S2Tag } from './components';
import { S2_NS } from './i18n';

interface SettingForm {
  mode: string;
  effectiveFrom: Dayjs;
  note?: string;
}

/**
 * How retro pay is taxed per legal entity (BR-PAY-064): in the payment month (default) or recalculated in its origin
 * month, and the origin-month recalculations of frozen runs for the supplementary 05/KK-TNCN.
 */
export function PitRetroPage() {
  const { t } = useTranslation(S2_NS);
  const fb = useFeedback();
  const choice = useStatutoryChoice();
  const asOf = `${choice.year}-12-01` as ISODate;
  const canConfigure = usePermission(P.PIT_RETRO);
  const settings = usePitRetroSettings(choice.legalEntityId, asOf, canConfigure);
  const report = usePitRetroReport(choice.legalEntityId, `${choice.year}-01-01` as ISODate, asOf);
  const set = useS2Mutation(api.pitRetroSet);
  const [editing, setEditing] = useState(false);
  const [form] = Form.useForm<SettingForm>();
  const r = report.data;

  const submit = () =>
    form.validateFields().then((v) =>
      set
        .mutateAsync({
          legalEntityId: choice.legalEntityId as string,
          mode: v.mode,
          effectiveFrom: v.effectiveFrom.startOf('month').format(ISO_DATE) as ISODate,
          note: v.note?.trim() || null,
        })
        .then(() => {
          setEditing(false);
          fb.saved();
        }),
    );

  return (
    <div>
      <PageHeader
        title={t('pitRetro.title')}
        subTitle={t('pitRetro.subTitle')}
        extra={
          <PermissionGate anyOf={P.PIT_RETRO}>
            <Button icon={<SettingOutlined />} disabled={!choice.legalEntityId} onClick={() => setEditing(true)}>
              {t('pitRetro.change')}
            </Button>
          </PermissionGate>
        }
      >
        <StatutoryBar choice={choice} mode="year" />
      </PageHeader>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('pitRetro.explain')} />
      <PermissionGate anyOf={P.PIT_RETRO}>
        <Descriptions size="small" column={2} style={{ marginBottom: 12 }}>
          <Descriptions.Item label={t('pitRetro.currentMode')}>
            <S2Tag status={settings.data?.currentMode ?? 'PAYMENT_MONTH'} />
          </Descriptions.Item>
        </Descriptions>
        <DataTable<PitRetroSetting>
          rowKey="id"
          data={settings.data?.history ?? []}
          isLoading={settings.isLoading}
          error={settings.error}
          locale={{ emptyText: t('pitRetro.noSettings') }}
          columns={[
            { title: t('field.effectiveFrom'), dataIndex: 'effectiveFrom', render: monthLabel },
            { title: t('field.mode'), dataIndex: 'mode', render: (m: string) => <S2Tag status={m} /> },
            { title: t('field.note'), dataIndex: 'note' },
          ]}
        />
      </PermissionGate>
      <Typography.Title level={5} style={{ marginTop: 16 }}>{t('pitRetro.recalculations')}</Typography.Title>
      {r ? (
        <Descriptions size="small" column={2} style={{ marginBottom: 12 }}>
          <Descriptions.Item label={t('field.taxableDelta')}>{money(r.taxableDelta)}</Descriptions.Item>
          <Descriptions.Item label={t('field.taxDelta')}>{money(r.taxDelta)}</Descriptions.Item>
        </Descriptions>
      ) : null}
      <DataTable<PitRetroRecalc>
        rowKey="id"
        data={r?.rows ?? []}
        isLoading={report.isLoading}
        error={report.error}
        locale={{ emptyText: t('pitRetro.empty') }}
        columns={[
          { title: t('field.employee'), key: 'emp', render: (_, x) => `${x.employeeNo ?? ''} ${x.fullName ?? ''}`.trim() },
          { title: t('field.originMonth'), dataIndex: 'originMonth', render: monthLabel },
          { title: t('field.paymentMonth'), dataIndex: 'paymentMonth', render: monthLabel },
          { title: t('field.taxableDelta'), dataIndex: 'taxableDelta', align: 'right', render: money },
          { title: t('field.originalTax'), dataIndex: 'originalTax', align: 'right', render: money },
          { title: t('field.recalculatedTax'), dataIndex: 'recalculatedTax', align: 'right', render: money },
          { title: t('field.taxDelta'), dataIndex: 'taxDelta', align: 'right', render: money },
        ]}
      />
      <Modal title={t('pitRetro.change')} open={editing} onCancel={() => setEditing(false)} okText={t('action.save')}
        confirmLoading={set.isPending} onOk={() => void submit().catch(() => undefined)} destroyOnHidden>
        {set.error ? <ProblemAlert error={set.error} style={{ marginBottom: 12 }} /> : null}
        <Form form={form} layout="vertical" preserve={false} initialValues={{ mode: 'ORIGIN_MONTH', effectiveFrom: dayjs().add(1, 'month').startOf('month') }}>
          <Form.Item name="mode" label={t('field.mode')} rules={[{ required: true }]}>
            <Select options={PIT_RETRO_MODES.map((m) => ({ value: m, label: t(`status.${m}`) }))} />
          </Form.Item>
          <Form.Item name="effectiveFrom" label={t('field.effectiveFrom')} rules={[{ required: true }]}>
            <DatePicker picker="month" format="MM/YYYY" style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="note" label={t('field.note')}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
