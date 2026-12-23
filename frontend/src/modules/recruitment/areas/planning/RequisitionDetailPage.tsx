import { useState } from 'react';
import { Button, Form, Input, InputNumber, Select, Space, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatMoney } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { SALARY_DISPLAYS, VISIBILITIES, type Opening, type Requisition, type TeamMember } from './api';
import { catalogueTeam, ClassificationTag, HiringTeamFields, HiringTeamTags, RecStatus, useOrgUnitName } from './components';
import { useCreateOpening, useOpenings, usePlanCheck, useRequisition, useRequisitionAction } from './queries';
import { PLANNING_NS } from './i18n';

/** One requisition: details, plan check (BR-REC-008), actions (submit, hold, resume, close, cancel) and its openings. */
export function RequisitionDetailPage({ requisitionId }: { requisitionId: UUID }) {
  const { t } = useTranslation(PLANNING_NS);
  const fb = useFeedback();
  const unitName = useOrgUnitName();
  const query = useRequisition(requisitionId);
  const check = usePlanCheck(requisitionId);
  const act = useRequisitionAction(requisitionId);
  const [creating, setCreating] = useState(false);
  const r = query.data;
  if (query.error) return <ProblemAlert error={query.error} />;
  if (!r) return null;
  const run = (action: 'submit' | 'hold' | 'resume' | 'close' | 'cancel') =>
    act.mutateAsync({ action }).then(() => fb.done(), fb.failed);
  return (
    <div>
      <PageHeader
        breadcrumb={[{ label: t('requisition.title'), to: '/recruitment/requisitions' }, { label: r.code }]}
        title={r.code}
        subTitle={
          <Space>
            <RecStatus status={r.status} />
            <ClassificationTag value={r.classification} />
          </Space>
        }
        extra={
          <PermissionGate anyOf={[P.REQUISITION_CREATE, P.REQUISITION_UPDATE]}>
            {['DRAFT', 'RETURNED'].includes(r.status) ? (
              <ConfirmButton type="primary" onConfirm={() => run('submit')}>
                {t('requisition.submit')}
              </ConfirmButton>
            ) : null}
            {r.status === 'APPROVED' ? <ConfirmButton onConfirm={() => run('hold')}>{t('requisition.hold')}</ConfirmButton> : null}
            {r.status === 'ON_HOLD' ? <Button onClick={() => void run('resume')}>{t('requisition.resume')}</Button> : null}
            {['APPROVED', 'ON_HOLD'].includes(r.status) ? <ConfirmButton onConfirm={() => run('close')}>{t('requisition.close')}</ConfirmButton> : null}
            {['DRAFT', 'RETURNED', 'PENDING_APPROVAL'].includes(r.status) ? (
              <ConfirmButton danger onConfirm={() => run('cancel')}>
                {t('requisition.cancel')}
              </ConfirmButton>
            ) : null}
          </PermissionGate>
        }
      />
      <DescriptionList
        items={[
          { label: t('common.orgUnit'), value: r.orgUnitName ?? unitName(r.orgUnitId) },
          { label: t('common.position'), value: r.jobTitleName ?? r.positionId },
          { label: t('requisition.reason'), value: t(`reason.${r.reason}`, { defaultValue: r.reason }) },
          { label: t('common.vacancies'), value: r.vacancies },
          { label: t('requisition.filled'), value: r.filledCount },
          { label: t('requisition.reserved'), value: r.reservedCount },
          { label: t('common.openVacancies'), value: r.openVacancies },
          { label: t('requisition.targetStartDate'), value: formatDate(r.targetStartDate) },
          ...(r.compensationVisible
            ? [
                { label: t('requisition.salaryMin'), value: formatMoney(r.salaryMin, r.currencyCode) },
                { label: t('requisition.salaryMax'), value: formatMoney(r.salaryMax, r.currencyCode) },
                { label: t('requisition.band'), value: r.bandMin != null ? `${formatMoney(r.bandMin, r.currencyCode)} – ${formatMoney(r.bandMax, r.currencyCode)}` : null, hideEmpty: true },
                { label: t('requisition.justification'), value: r.outOfBandJustification, hideEmpty: true },
              ]
            : []),
          { label: t('team.title'), value: r.hiringTeam.length ? <HiringTeamTags team={r.hiringTeam} /> : null, span: 3, hideEmpty: true },
          { label: t('requisition.jd'), value: r.jdText, span: 3, hideEmpty: true },
        ]}
      />
      {check.data ? (
        <>
          <Typography.Title level={5} style={{ marginTop: 16 }}>
            {t('requisition.planCheck')}
          </Typography.Title>
          <DescriptionList
            items={[
              { label: t('requisition.classification'), value: <ClassificationTag value={check.data.classification} /> },
              { label: t('plan.plannedHc'), value: check.data.plannedHc },
              { label: t('plan.actualHc'), value: check.data.actualHc },
              { label: t('requisition.available'), value: check.data.available },
            ]}
          />
        </>
      ) : null}
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        {t('requisition.openings')}
      </Typography.Title>
      {r.status === 'APPROVED' ? (
        <PermissionGate anyOf={P.OPENING_UPDATE}>
          <Button icon={<PlusOutlined />} style={{ marginBottom: 8 }} onClick={() => setCreating(true)}>
            {t('requisition.createOpening')}
          </Button>
        </PermissionGate>
      ) : null}
      <OpeningsOf requisitionId={r.id} />
      {creating ? <CreateOpeningDrawer requisition={r} onClose={() => setCreating(false)} /> : null}
    </div>
  );
}

function OpeningsOf({ requisitionId }: { requisitionId: UUID }) {
  const { t } = useTranslation(PLANNING_NS);
  const query = useOpenings({ requisitionId });
  return (
    <DataTable<Opening>
      data={query.data}
      isLoading={query.isLoading}
      error={query.error}
      locale={{ emptyText: t('opening.empty') }}
      columns={[
        {
          title: t('common.code'),
          dataIndex: 'code',
          render: (code: string, row) => (
            <Link to="/recruitment/openings/$openingId" params={{ openingId: row.id }}>
              {code}
            </Link>
          ),
        },
        { title: t('opening.titleVi'), dataIndex: 'titleVi' },
        { title: t('common.vacancies'), dataIndex: 'vacancies', align: 'right' },
        { title: t('opening.visibility'), dataIndex: 'visibility', render: (v: string) => t(`visibility.${v}`) },
        { title: t('common.status'), dataIndex: 'status', render: (s: string) => <RecStatus status={s} /> },
      ]}
    />
  );
}

interface OpeningValues {
  titleVi: string;
  titleEn?: string;
  vacancies?: number;
  salaryDisplay: string;
  visibility: string;
  jdVi?: string;
  requirements?: string;
  hiringTeam?: TeamMember[];
}

function CreateOpeningDrawer({ requisition, onClose }: { requisition: Requisition; onClose: () => void }) {
  const { t } = useTranslation(PLANNING_NS);
  const fb = useFeedback();
  const navigate = useNavigate();
  const [form] = Form.useForm<OpeningValues>();
  const create = useCreateOpening();
  const submit = async () => {
    let v: OpeningValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const saved = await create.mutateAsync({
        requisitionId: requisition.id,
        titleVi: v.titleVi.trim(),
        titleEn: v.titleEn?.trim() || null,
        vacancies: v.vacancies,
        salaryDisplay: v.salaryDisplay,
        visibility: v.visibility,
        jdVi: v.jdVi?.trim() || null,
        requirements: v.requirements?.trim() || null,
        hiringTeam: (v.hiringTeam ?? []).map((m) => ({ userAccountId: m.userAccountId.trim(), role: m.role })),
      });
      fb.created();
      onClose();
      void navigate({ to: '/recruitment/openings/$openingId', params: { openingId: saved.id } });
    } catch {
      // shown by the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('requisition.createOpening')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form<OpeningValues>
        form={form}
        layout="vertical"
        initialValues={{
          salaryDisplay: 'NEGOTIABLE',
          visibility: 'PUBLIC',
          jdVi: requisition.jdText ?? undefined,
          hiringTeam: catalogueTeam(requisition.hiringTeam),
        }}
      >
        <Form.Item name="titleVi" label={t('opening.titleVi')} rules={[{ required: true }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="titleEn" label={t('opening.titleEn')}>
          <Input maxLength={200} />
        </Form.Item>
        <Space wrap>
          <Form.Item name="vacancies" label={t('common.vacancies')}>
            <InputNumber min={1} max={requisition.vacancies} />
          </Form.Item>
          <Form.Item name="salaryDisplay" label={t('opening.salaryDisplay')}>
            <Select style={{ width: 200 }} options={SALARY_DISPLAYS.map((s) => ({ value: s, label: t(`salaryDisplay.${s}`) }))} />
          </Form.Item>
          <Form.Item name="visibility" label={t('opening.visibility')}>
            <Select style={{ width: 180 }} options={VISIBILITIES.map((s) => ({ value: s, label: t(`visibility.${s}`) }))} />
          </Form.Item>
        </Space>
        <Form.Item name="jdVi" label={t('opening.jdVi')}>
          <Input.TextArea rows={4} />
        </Form.Item>
        <Form.Item name="requirements" label={t('opening.requirements')}>
          <Input.TextArea rows={3} />
        </Form.Item>
        <HiringTeamFields />
      </Form>
    </FormDrawer>
  );
}
