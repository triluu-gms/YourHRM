import { useState } from 'react';
import { Alert, Button, Form, Input, Modal, Select, Space } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { EmployeeSelect, LegalEntitySelect, runMonth, useLegalEntities } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { EVENT_TYPES, INTAKE_STATUSES, peopleEventsApi, type Intake, type IntakeFilter } from './api';
import { PEOPLE_EVENTS_NS } from './i18n';

const KEY = ['pay', 'people-events'] as const;

/**
 * People events applied to payroll (BR-PAY-086 P2, BR-PAY-094): what each event became (a pay input or a deduction
 * order), the ones waiting for an open period or a C&amp;B decision, retry and ignore.
 */
export function PeopleEventsPage() {
  const { t } = useTranslation(PEOPLE_EVENTS_NS);
  const fb = useFeedback();
  const qc = useQueryClient();
  const les = useLegalEntities();
  const canUpdate = usePermission(P.PEOPLE_EVENT_UPDATE);
  const [picked, setPicked] = useState<UUID | null | undefined>();
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const [eventType, setEventType] = useState<string | undefined>();
  const [ignoring, setIgnoring] = useState<Intake | null>(null);
  const legalEntityId = picked === undefined ? les.data?.[0]?.id : (picked ?? undefined);
  const filter: IntakeFilter = { legalEntityId, employmentId, status, eventType };
  const list = useQuery({ queryKey: [...KEY, filter], queryFn: () => peopleEventsApi.list(filter), enabled: !!(legalEntityId || employmentId) });
  const done = () => void qc.invalidateQueries({ queryKey: KEY });
  const retry = useMutation({ mutationFn: peopleEventsApi.retry, onSuccess: done });
  const retryPending = useMutation({ mutationFn: peopleEventsApi.retryPending, onSuccess: done });
  const ignore = useMutation({ mutationFn: (a: { id: UUID; reason: string }) => peopleEventsApi.ignore(a.id, a.reason), onSuccess: done });
  const [form] = Form.useForm<{ reason: string }>();

  return (
    <div>
      <PageHeader
        title={t('title')}
        subTitle={t('subTitle')}
        extra={
          canUpdate ? (
            <ConfirmButton
              icon={<ReloadOutlined />}
              title={t('retryPending')}
              onConfirm={async () => {
                try {
                  const r = await retryPending.mutateAsync();
                  fb.done(t('retryPendingDone', { applied: r.applied ?? 0 }));
                } catch (e) {
                  fb.failed(e);
                }
              }}
            >
              {t('retryPending')}
            </ConfirmButton>
          ) : null
        }
      >
        <Space wrap>
          <LegalEntitySelect aria-label={t('field.legalEntity')} placeholder={t('field.legalEntity')} style={{ width: 240 }} value={legalEntityId} onChange={(v) => setPicked(v ?? null)} />
          <EmployeeSelect aria-label={t('field.employee')} legalEntityId={legalEntityId} style={{ width: 260 }} value={employmentId} onChange={setEmploymentId} />
          <Select aria-label={t('field.status')} placeholder={t('field.status')} allowClear style={{ width: 200 }} value={status} onChange={setStatus} options={INTAKE_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))} />
          <Select aria-label={t('field.eventType')} placeholder={t('field.eventType')} allowClear style={{ width: 220 }} value={eventType} onChange={setEventType} options={EVENT_TYPES.map((s) => ({ value: s, label: t(`eventType.${s}`) }))} />
        </Space>
      </PageHeader>
      {!legalEntityId && !employmentId ? <Alert type="info" showIcon message={t('pickFilter')} /> : null}
      {legalEntityId || employmentId ? (
        <DataTable<Intake>
          data={list.data ?? []}
          isLoading={list.isLoading}
          error={list.error}
          locale={{ emptyText: t('empty') }}
          columns={[
            { title: t('field.eventType'), dataIndex: 'eventType', render: (x: string) => t(`eventType.${x}`, { defaultValue: x }) },
            { title: t('field.employee'), key: 'emp', render: (_, i) => `${i.employeeNo ?? ''} – ${i.fullName ?? ''}` },
            { title: t('field.referenceNo'), dataIndex: 'referenceNo' },
            { title: t('field.targetMonth'), dataIndex: 'targetMonth', render: (d?: string | null) => (d ? runMonth(d) : '') },
            { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (v?: number | null) => (v == null ? '' : formatMoney(v)) },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={{ [s]: t(`status.${s}`, { defaultValue: s }) }} /> },
            { title: t('field.appliedKind'), dataIndex: 'appliedKind', render: (k?: string | null) => (k ? t(`appliedKind.${k}`, { defaultValue: k }) : '') },
            { title: t('field.message'), dataIndex: 'message' },
            {
              title: '',
              key: 'actions',
              align: 'right',
              render: (_, i) =>
                canUpdate && ['PENDING', 'NEEDS_REVIEW', 'FAILED'].includes(i.status) ? (
                  <Space>
                    <Button
                      size="small"
                      onClick={async () => {
                        try {
                          await retry.mutateAsync(i.id);
                          fb.done(t('action.retryDone'));
                        } catch (e) {
                          fb.failed(e);
                        }
                      }}
                    >
                      {t('action.retry')}
                    </Button>
                    <Button size="small" danger onClick={() => setIgnoring(i)}>
                      {t('action.ignore')}
                    </Button>
                  </Space>
                ) : null,
            },
          ]}
        />
      ) : null}
      {ignoring ? (
        <Modal
          open
          title={t('action.ignoreTitle')}
          okText={t('action.ignore')}
          confirmLoading={ignore.isPending}
          onCancel={() => setIgnoring(null)}
          onOk={async () => {
            let v: { reason: string };
            try {
              v = await form.validateFields();
            } catch {
              return;
            }
            try {
              await ignore.mutateAsync({ id: ignoring.id, reason: v.reason.trim() });
              fb.done(t('action.ignoreDone'));
              setIgnoring(null);
            } catch (e) {
              fb.failed(e);
            }
          }}
        >
          <Form form={form} layout="vertical">
            <Form.Item name="reason" label={t('action.ignoreReason')} rules={[{ required: true, whitespace: true, message: t('action.ignoreRequired') }]}>
              <Input.TextArea rows={2} maxLength={500} />
            </Form.Item>
          </Form>
        </Modal>
      ) : null}
    </div>
  );
}
