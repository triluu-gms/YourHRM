import { useState } from 'react';
import { Button, DatePicker, Form, Input, InputNumber, Select, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, FormDrawer, MoneyInput, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, ISO_DATE } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { REQUISITION_REASONS, REQUISITION_STATUSES, type Requisition, type TeamMember } from './api';
import { ClassificationTag, HiringTeamFields, LegalEntitySelect, OrgUnitSelect, RecStatus, useOrgUnitName } from './components';
import { useCreateRequisition, useRequisitions } from './queries';
import { PLANNING_NS } from './i18n';

/** Job requisitions (BR-REC-007..011) in the caller's data scope. */
export function RequisitionsPage() {
  const { t } = useTranslation(PLANNING_NS);
  const navigate = useNavigate();
  const unitName = useOrgUnitName();
  const [status, setStatus] = useState<string | undefined>();
  const [creating, setCreating] = useState(false);
  const query = useRequisitions({ status });
  return (
    <div>
      <PageHeader
        title={t('requisition.title')}
        subTitle={t('requisition.subtitle')}
        extra={
          <PermissionGate anyOf={P.REQUISITION_CREATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('requisition.create')}
            </Button>
          </PermissionGate>
        }
      />
      <Space style={{ marginBottom: 12 }}>
        <Select<string>
          allowClear
          aria-label={t('common.status')}
          placeholder={t('common.status')}
          style={{ width: 220 }}
          value={status}
          onChange={setStatus}
          options={REQUISITION_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
        />
      </Space>
      <DataTable<Requisition>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('requisition.empty') }}
        onRow={(row) => ({ style: { cursor: 'pointer' }, onClick: () => void navigate({ to: '/recruitment/requisitions/$requisitionId', params: { requisitionId: row.id } }) })}
        columns={[
          {
            title: t('common.code'),
            dataIndex: 'code',
            render: (code: string, row) => (
              <Link to="/recruitment/requisitions/$requisitionId" params={{ requisitionId: row.id }} onClick={(e) => e.stopPropagation()}>
                {code}
              </Link>
            ),
          },
          { title: t('common.orgUnit'), key: 'unit', render: (_, r) => r.orgUnitName ?? unitName(r.orgUnitId) },
          { title: t('common.position'), key: 'pos', render: (_, r) => r.jobTitleName ?? r.positionId?.slice(0, 8) ?? '—' },
          { title: t('requisition.classification'), dataIndex: 'classification', render: (c: Requisition['classification']) => <ClassificationTag value={c} /> },
          { title: t('common.vacancies'), dataIndex: 'vacancies', align: 'right' },
          { title: t('common.openVacancies'), dataIndex: 'openVacancies', align: 'right' },
          { title: t('requisition.targetStartDate'), dataIndex: 'targetStartDate', render: (d?: string | null) => formatDate(d) },
          { title: t('common.status'), dataIndex: 'status', render: (s: string) => <RecStatus status={s} /> },
        ]}
      />
      {creating ? (
        <CreateRequisitionDrawer
          onClose={() => setCreating(false)}
          onSaved={(r) => void navigate({ to: '/recruitment/requisitions/$requisitionId', params: { requisitionId: r.id } })}
        />
      ) : null}
    </div>
  );
}

interface Values {
  legalEntityId: UUID;
  orgUnitId: UUID;
  positionId?: string;
  vacancies: number;
  reason: string;
  targetStartDate?: Dayjs;
  salaryMin?: number;
  salaryMax?: number;
  outOfBandJustification?: string;
  jdText?: string;
  hiringTeam?: TeamMember[];
}

function CreateRequisitionDrawer({ onClose, onSaved }: { onClose: () => void; onSaved: (r: Requisition) => void }) {
  const { t } = useTranslation(PLANNING_NS);
  const fb = useFeedback();
  const canSeePay = usePermission(P.REQUISITION_COMPENSATION_VIEW);
  const [form] = Form.useForm<Values>();
  const legalEntityId = Form.useWatch('legalEntityId', form);
  const create = useCreateRequisition();
  const submit = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const saved = await create.mutateAsync({
        legalEntityId: v.legalEntityId,
        orgUnitId: v.orgUnitId,
        positionId: v.positionId?.trim() || null,
        vacancies: v.vacancies,
        reason: v.reason,
        targetStartDate: v.targetStartDate ? v.targetStartDate.format(ISO_DATE) : null,
        salaryMin: v.salaryMin ?? null,
        salaryMax: v.salaryMax ?? null,
        outOfBandJustification: v.outOfBandJustification?.trim() || null,
        jdText: v.jdText?.trim() || null,
        hiringTeam: (v.hiringTeam ?? []).map((m) => ({ userAccountId: m.userAccountId.trim(), role: m.role })),
      });
      fb.created();
      onSaved(saved);
      onClose();
    } catch {
      // shown by the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('requisition.create')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form<Values> form={form} layout="vertical" initialValues={{ vacancies: 1, reason: 'NEW' }}>
        <Form.Item name="legalEntityId" label={t('common.legalEntity')} rules={[{ required: true }]}>
          <LegalEntitySelect />
        </Form.Item>
        <Form.Item name="orgUnitId" label={t('common.orgUnit')} rules={[{ required: true }]}>
          <OrgUnitSelect legalEntityId={legalEntityId} />
        </Form.Item>
        <Form.Item name="positionId" label={t('common.positionId')}>
          <Input />
        </Form.Item>
        <Space wrap>
          <Form.Item name="vacancies" label={t('common.vacancies')} rules={[{ required: true }]}>
            <InputNumber min={1} />
          </Form.Item>
          <Form.Item name="reason" label={t('requisition.reason')} rules={[{ required: true }]}>
            <Select style={{ width: 180 }} options={REQUISITION_REASONS.map((r) => ({ value: r, label: t(`reason.${r}`) }))} />
          </Form.Item>
          <Form.Item name="targetStartDate" label={t('requisition.targetStartDate')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
        </Space>
        {canSeePay ? (
          <>
            <Space wrap>
              <Form.Item name="salaryMin" label={t('requisition.salaryMin')}>
                <MoneyInput />
              </Form.Item>
              <Form.Item name="salaryMax" label={t('requisition.salaryMax')}>
                <MoneyInput />
              </Form.Item>
            </Space>
            <Form.Item name="outOfBandJustification" label={t('requisition.justification')}>
              <Input.TextArea rows={2} />
            </Form.Item>
          </>
        ) : null}
        <Form.Item name="jdText" label={t('requisition.jd')}>
          <Input.TextArea rows={4} />
        </Form.Item>
        <HiringTeamFields />
      </Form>
    </FormDrawer>
  );
}
