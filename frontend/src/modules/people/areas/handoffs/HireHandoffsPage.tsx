import { useState } from 'react';
import {
  Alert,
  App,
  Button,
  DatePicker,
  Drawer,
  Form,
  Input,
  InputNumber,
  Modal,
  Select,
  Space,
  Tag,
  Typography,
} from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import dayjs, { type Dayjs } from 'dayjs';
import { ApiProblem, type UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { PeoplePermissions as P } from '../../permissions';
import {
  CodeValueSelect,
  CountrySelect,
  EmployeeSelect,
  GradeSelect,
  JobTitleSelect,
  LocationSelect,
  OrgUnitSelect,
} from '../../common/Pickers';
import {
  HANDOFF_STATUSES,
  handoffApi,
  type AcceptBody,
  type AcceptWarning,
  type Handoff,
  type HandoffStatus,
  type TransferBody,
  type TransferPrefill,
} from './api';
import { HANDOFFS_NS } from './i18n';

const keys = {
  all: ['people', 'hire-handoffs'] as const,
  list: (status?: HandoffStatus) => ['people', 'hire-handoffs', status ?? 'ALL'] as const,
};

const STATUS_COLOR: Record<HandoffStatus, string> = {
  RECEIVED: 'blue',
  PROCESSED: 'green',
  REJECTED: 'red',
  WITHDRAWN: 'default',
};

const DATE_FORMAT = 'DD/MM/YYYY';

interface AcceptForm {
  workerCategoryCode?: string;
  contractTypeCode?: string;
  nationalIdType?: string;
  nationalId?: string;
  taxCode?: string;
  siNumber?: string;
  payBasis?: 'GROSS' | 'NET';
  baseSalaryAmount?: number;
  agreedNetAmount?: number;
  hireDate?: Dayjs;
  signatoryName?: string;
  signatoryTitle?: string;
  acknowledgeWarnings?: boolean;
  genderCode?: string;
  nationalityCode?: string;
}

/** PPL-P2C-12: the accept API names the wrong field (`person.genderCode`); the drawer field to correct. */
export const PROBLEM_FIELDS: Record<string, keyof AcceptForm> = {
  'person.genderCode': 'genderCode',
  'person.nationalityCode': 'nationalityCode',
};

/** The drawer field named by a 422 of the accept API, if any. */
export function problemField(error: unknown): keyof AcceptForm | undefined {
  if (!(error instanceof ApiProblem)) return undefined;
  const field = error.problem.field;
  return typeof field === 'string' ? PROBLEM_FIELDS[field] : undefined;
}

/** Converts the drawer's values to the accept body: blank parts are left out (the server defaults them). */
export function toAcceptBody(v: AcceptForm): AcceptBody {
  const body: AcceptBody = {};
  if (v.workerCategoryCode) body.workerCategoryCode = v.workerCategoryCode;
  if (v.hireDate) body.hireDate = v.hireDate.format('YYYY-MM-DD');
  if (v.contractTypeCode) body.contract = { contractTypeCode: v.contractTypeCode };
  if (v.baseSalaryAmount) {
    body.salary = {
      payBasis: v.payBasis ?? 'GROSS',
      baseSalaryAmount: v.baseSalaryAmount,
      ...(v.payBasis === 'NET' && v.agreedNetAmount ? { agreedNetAmount: v.agreedNetAmount } : {}),
    };
  }
  if (v.nationalId) {
    body.nationalIdType = v.nationalIdType ?? 'CCCD';
    body.nationalId = v.nationalId;
  }
  if (v.taxCode) body.taxCode = v.taxCode;
  if (v.siNumber) body.siNumber = v.siNumber;
  if (v.signatoryName) body.signatoryName = v.signatoryName;
  if (v.signatoryTitle) body.signatoryTitle = v.signatoryTitle;
  if (v.acknowledgeWarnings) body.acknowledgeWarnings = true;
  if (v.genderCode) body.genderCode = v.genderCode;
  if (v.nationalityCode) body.nationalityCode = v.nationalityCode;
  return body;
}

interface TransferForm {
  effectiveDate?: Dayjs;
  orgUnitId?: UUID;
  locationId?: UUID;
  jobTitleId?: UUID;
  gradeId?: UUID;
  managerEmploymentId?: UUID;
  payBasis?: 'GROSS' | 'NET';
  baseSalaryAmount?: number;
  agreedNetAmount?: number;
  signatoryName?: string;
  signatoryTitle?: string;
}

/** PPL-P2C-10: the transfer form prefilled from the hand-off. */
export function transferInitial(p: TransferPrefill): TransferForm {
  return {
    effectiveDate: p.effectiveDate ? dayjs(p.effectiveDate) : undefined,
    orgUnitId: p.assignment.orgUnitId ?? undefined,
    locationId: p.assignment.locationId ?? undefined,
    jobTitleId: p.assignment.jobTitleId ?? undefined,
    gradeId: p.assignment.gradeId ?? undefined,
    managerEmploymentId: p.assignment.managerEmploymentId ?? undefined,
    payBasis: p.compensation?.salaryBasis === 'NET' ? 'NET' : 'GROSS',
    baseSalaryAmount: p.compensation?.baseSalaryAmount ?? undefined,
    agreedNetAmount: p.compensation?.agreedNetAmount ?? undefined,
  };
}

/** PPL-P2C-10: the transfer body; the salary change only when an agreed salary is given. */
export function toTransferBody(v: TransferForm, prefill: TransferPrefill): TransferBody {
  const body: TransferBody = {
    assignment: {
      orgUnitId: v.orgUnitId ?? null,
      locationId: v.locationId ?? null,
      jobTitleId: v.jobTitleId ?? null,
      gradeId: v.gradeId ?? null,
      managerEmploymentId: v.managerEmploymentId ?? null,
      positionId: prefill.assignment.positionId ?? null,
      fte: prefill.assignment.fte ?? null,
    },
  };
  if (v.effectiveDate) body.effectiveDate = v.effectiveDate.format('YYYY-MM-DD');
  if (v.baseSalaryAmount) {
    body.salary = {
      payBasis: v.payBasis ?? 'GROSS',
      baseSalaryAmount: v.baseSalaryAmount,
      ...(v.payBasis === 'NET' && v.agreedNetAmount ? { agreedNetAmount: v.agreedNetAmount } : {}),
    };
  }
  if (v.signatoryName) body.signatoryName = v.signatoryName;
  if (v.signatoryTitle) body.signatoryTitle = v.signatoryTitle;
  return body;
}

/** Recruitment hand-offs waiting for HR (BR-PPL-050..053): accept into a pre-hire, reject, close a review. */
export function HireHandoffsPage() {
  const { t } = useTranslation(HANDOFFS_NS);
  const qc = useQueryClient();
  const [status, setStatus] = useState<HandoffStatus | undefined>('RECEIVED');
  const [accepting, setAccepting] = useState<Handoff | null>(null);
  const [rejecting, setRejecting] = useState<Handoff | null>(null);
  const [reviewing, setReviewing] = useState<Handoff | null>(null);
  const [transferring, setTransferring] = useState<Handoff | null>(null);
  const query = useQuery({ queryKey: keys.list(status), queryFn: () => handoffApi.list(status) });
  const refresh = () => qc.invalidateQueries({ queryKey: keys.all });

  return (
    <div>
      <PageHeader title={t('title')} subTitle={t('intro')}>
        <Select<HandoffStatus>
          allowClear
          aria-label={t('field.status')}
          placeholder={t('allStatuses')}
          style={{ width: 220 }}
          value={status}
          onChange={setStatus}
          options={HANDOFF_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
        />
      </PageHeader>
      <DataTable<Handoff>
        rowKey="hireId"
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('field.fullName'), dataIndex: 'fullName' },
          { title: t('field.type'), dataIndex: 'handoffType', render: (v: string) => t(`type.${v}`) },
          { title: t('field.startDate'), dataIndex: 'startDate', render: (d?: string | null) => formatDate(d) },
          {
            title: t('field.status'),
            dataIndex: 'status',
            render: (s: HandoffStatus, h) => (
              <Space size={4}>
                <Tag color={STATUS_COLOR[s]}>{t(`status.${s}`)}</Tag>
                {h.needsReview ? <Tag color="orange">{t('needsReview')}</Tag> : null}
                {h.transferRequestId ? <Tag color="gold">{t('transfer.pending')}</Tag> : null}
              </Space>
            ),
          },
          {
            title: t('field.employee'),
            dataIndex: 'employmentId',
            render: (id?: UUID | null) =>
              id ? (
                <Link to="/people/employees/$employmentId" params={{ employmentId: id }}>
                  {t('openEmployee')}
                </Link>
              ) : null,
          },
          {
            title: '',
            key: 'actions',
            render: (_: unknown, h) => (
              <PermissionGate anyOf={P.EMPLOYMENT_CREATE}>
                <Space>
                  {h.status === 'RECEIVED' && h.handoffType === 'NEW_HIRE' ? (
                    <Button size="small" type="primary" onClick={() => setAccepting(h)}>
                      {t('accept.action')}
                    </Button>
                  ) : null}
                  {h.status === 'RECEIVED' && h.handoffType === 'INTERNAL_TRANSFER' && !h.transferRequestId ? (
                    <Button size="small" type="primary" onClick={() => setTransferring(h)}>
                      {t('transfer.action')}
                    </Button>
                  ) : null}
                  {h.status === 'RECEIVED' ? (
                    <Button size="small" danger onClick={() => setRejecting(h)}>
                      {t('reject.action')}
                    </Button>
                  ) : null}
                  {h.needsReview ? (
                    <Button size="small" onClick={() => setReviewing(h)}>
                      {t('reviewDone')}
                    </Button>
                  ) : null}
                </Space>
              </PermissionGate>
            ),
          },
        ]}
      />
      {accepting ? (
        <AcceptDrawer
          handoff={accepting}
          onClose={() => setAccepting(null)}
          onDone={() => {
            setAccepting(null);
            void refresh();
          }}
        />
      ) : null}
      {reviewing ? (
        <ReviewModal
          handoff={reviewing}
          onClose={() => setReviewing(null)}
          onDone={() => {
            setReviewing(null);
            void refresh();
          }}
        />
      ) : null}
      {transferring ? (
        <TransferDrawer
          handoff={transferring}
          onClose={() => setTransferring(null)}
          onDone={() => {
            setTransferring(null);
            void refresh();
          }}
        />
      ) : null}
      {rejecting ? (
        <RejectModal
          handoff={rejecting}
          onClose={() => setRejecting(null)}
          onDone={() => {
            setRejecting(null);
            void refresh();
          }}
        />
      ) : null}
    </div>
  );
}

function AcceptDrawer({ handoff, onClose, onDone }: { handoff: Handoff; onClose: () => void; onDone: () => void }) {
  const { t } = useTranslation(HANDOFFS_NS);
  const fb = useFeedback();
  const { message } = App.useApp();
  const [form] = Form.useForm<AcceptForm>();
  const payBasis = Form.useWatch('payBasis', form);
  const accept = useMutation({
    mutationFn: (body: AcceptBody) => handoffApi.accept(handoff.hireId, body),
    onSuccess: (r) => {
      fb.done(t('accept.done', { employeeNo: r.hire.employeeNo }));
      (r.warnings ?? []).forEach((w: AcceptWarning) =>
        message.warning(t(`warning.${w.code}`, { reason: w.reason ?? '', defaultValue: w.message ?? w.code })),
      );
      onDone();
    },
    onError: (e) => {
      // PPL-P2C-12: a wrong code of the hand-off is shown on its field for HR to choose the right one
      const field = problemField(e);
      if (field) {
        form.setFields([{ name: field, errors: [t('accept.wrongCode')] }]);
      }
      fb.failed(e);
    },
  });
  const offerContract = handoff.assignment.contractTypeCode as string | undefined;
  return (
    <Drawer
      open
      width={520}
      title={t('accept.title', { name: handoff.fullName ?? '' })}
      onClose={onClose}
      extra={
        <Button type="primary" loading={accept.isPending} onClick={() => form.submit()}>
          {t('accept.submit')}
        </Button>
      }
    >
      <Space direction="vertical" style={{ width: '100%' }}>
        <Alert type="info" showIcon message={t('accept.hint')} />
        <Typography.Text type="secondary">
          {t('accept.offer', { start: formatDate(handoff.startDate), contract: offerContract ?? '—' })}
        </Typography.Text>
        <Form<AcceptForm>
          form={form}
          layout="vertical"
          initialValues={{ workerCategoryCode: 'EMPLOYEE', payBasis: 'GROSS', nationalIdType: 'CCCD' }}
          onFinish={(v) => accept.mutate(toAcceptBody(v))}
        >
          <Form.Item name="workerCategoryCode" label={t('field.workerCategory')}>
            <Input />
          </Form.Item>
          <Form.Item name="hireDate" label={t('field.hireDate')}>
            <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item
            name="genderCode"
            label={t('field.gender')}
            extra={t('field.fromHandoff', { value: handoff.genderCode ?? '—' })}
          >
            <CodeValueSelect list="GENDER" />
          </Form.Item>
          <Form.Item
            name="nationalityCode"
            label={t('field.nationality')}
            extra={t('field.fromHandoff', { value: handoff.nationalityCode ?? '—' })}
          >
            <CountrySelect nationality />
          </Form.Item>
          <Form.Item name="contractTypeCode" label={t('field.contractType')} extra={t('field.contractTypeHint')}>
            <Input placeholder={offerContract} />
          </Form.Item>
          <Space.Compact block>
            <Form.Item name="nationalIdType" label={t('field.idType')} style={{ width: 140 }}>
              <Select options={['CCCD', 'PASSPORT', 'CMND'].map((v) => ({ value: v, label: v }))} />
            </Form.Item>
            <Form.Item name="nationalId" label={t('field.nationalId')} extra={t('field.pulledHint')} style={{ flex: 1 }}>
              <Input autoComplete="off" />
            </Form.Item>
          </Space.Compact>
          <Form.Item name="taxCode" label={t('field.taxCode')}>
            <Input autoComplete="off" />
          </Form.Item>
          <Form.Item name="siNumber" label={t('field.siNumber')}>
            <Input autoComplete="off" />
          </Form.Item>
          <Form.Item name="payBasis" label={t('field.payBasis')}>
            <Select options={[{ value: 'GROSS', label: 'GROSS' }, { value: 'NET', label: 'NET' }]} />
          </Form.Item>
          <Form.Item name="baseSalaryAmount" label={t('field.baseSalary')} extra={t('field.pulledHint')}>
            <InputNumber min={0} style={{ width: '100%' }} />
          </Form.Item>
          {payBasis === 'NET' ? (
            <Form.Item name="agreedNetAmount" label={t('field.agreedNet')}>
              <InputNumber min={0} style={{ width: '100%' }} />
            </Form.Item>
          ) : null}
          <Form.Item name="signatoryName" label={t('field.signatoryName')}>
            <Input />
          </Form.Item>
          <Form.Item name="signatoryTitle" label={t('field.signatoryTitle')}>
            <Input />
          </Form.Item>
        </Form>
      </Space>
    </Drawer>
  );
}

function RejectModal({ handoff, onClose, onDone }: { handoff: Handoff; onClose: () => void; onDone: () => void }) {
  const { t } = useTranslation(HANDOFFS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ reasonCode: string; reason: string }>();
  const reject = useMutation({
    mutationFn: (v: { reasonCode: string; reason: string }) => handoffApi.reject(handoff.hireId, v.reasonCode, v.reason),
    onSuccess: () => {
      fb.done(t('reject.done'));
      onDone();
    },
    onError: (e) => fb.failed(e),
  });
  return (
    <Modal
      open
      title={t('reject.title', { name: handoff.fullName ?? '' })}
      okText={t('reject.submit')}
      okButtonProps={{ danger: true, loading: reject.isPending }}
      onOk={() => form.submit()}
      onCancel={onClose}
    >
      <Form form={form} layout="vertical" onFinish={(v) => reject.mutate(v)}>
        <Form.Item name="reasonCode" label={t('field.reasonCode')} rules={[{ required: true }]}>
          <Select
            options={['DUPLICATE_PERSON', 'DATA_INCOMPLETE', 'NOT_ELIGIBLE', 'OTHER'].map((c) => ({
              value: c,
              label: t(`reason.${c}`),
            }))}
          />
        </Form.Item>
        <Form.Item name="reason" label={t('field.reason')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={3} maxLength={1000} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** PPL-P2C-09: closing the review flag needs a note of what was done (1..500). */
function ReviewModal({ handoff, onClose, onDone }: { handoff: Handoff; onClose: () => void; onDone: () => void }) {
  const { t } = useTranslation(HANDOFFS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ resolution: string }>();
  const done = useMutation({
    mutationFn: (v: { resolution: string }) => handoffApi.reviewDone(handoff.hireId, v.resolution.trim()),
    onSuccess: () => {
      fb.done(t('reviewed'));
      onDone();
    },
    onError: (e) => fb.failed(e),
  });
  return (
    <Modal
      open
      title={t('review.title', { name: handoff.fullName ?? '' })}
      okText={t('reviewDone')}
      okButtonProps={{ loading: done.isPending }}
      onOk={() => form.submit()}
      onCancel={onClose}
    >
      {handoff.reviewNote ? <Alert type="warning" showIcon message={handoff.reviewNote} /> : null}
      <Form form={form} layout="vertical" onFinish={(v) => done.mutate(v)}>
        <Form.Item
          name="resolution"
          label={t('review.resolution')}
          extra={t('review.hint')}
          rules={[{ required: true, whitespace: true }, { max: 500 }]}
        >
          <Input.TextArea rows={3} maxLength={500} showCount />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** PPL-P2C-10: an internal transfer as a job change of the existing employment, prefilled from the hand-off. */
function TransferDrawer({ handoff, onClose, onDone }: { handoff: Handoff; onClose: () => void; onDone: () => void }) {
  const { t } = useTranslation(HANDOFFS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<TransferForm>();
  const payBasis = Form.useWatch('payBasis', form);
  const prefill = useQuery({
    queryKey: ['people', 'hire-handoffs', handoff.hireId, 'transfer-prefill'],
    queryFn: () => handoffApi.transferPrefill(handoff.hireId),
  });
  const transfer = useMutation({
    mutationFn: (body: TransferBody) => handoffApi.transfer(handoff.hireId, body),
    onSuccess: (r) => {
      fb.done(r.handoff.status === 'PROCESSED' ? t('transfer.applied') : t('transfer.submitted'));
      onDone();
    },
    onError: (e) => fb.failed(e),
  });
  const le = handoff.legalEntityId;
  return (
    <Drawer
      open
      width={520}
      title={t('transfer.title', { name: handoff.fullName ?? '' })}
      onClose={onClose}
      extra={
        <Button type="primary" loading={transfer.isPending} disabled={!prefill.data} onClick={() => form.submit()}>
          {t('transfer.submit')}
        </Button>
      }
    >
      <Space direction="vertical" style={{ width: '100%' }}>
        <Alert type="info" showIcon message={t('transfer.hint')} />
        {prefill.error ? <Alert type="error" showIcon message={(prefill.error as Error).message} /> : null}
        {prefill.data ? (
          <Form<TransferForm>
            form={form}
            layout="vertical"
            initialValues={transferInitial(prefill.data)}
            onFinish={(v) => transfer.mutate(toTransferBody(v, prefill.data!))}
          >
            <Form.Item name="effectiveDate" label={t('field.effectiveDate')} rules={[{ required: true }]}>
              <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="orgUnitId" label={t('field.orgUnit')} rules={[{ required: true }]}>
              <OrgUnitSelect legalEntityId={le} />
            </Form.Item>
            <Form.Item name="locationId" label={t('field.location')}>
              <LocationSelect legalEntityId={le} />
            </Form.Item>
            <Form.Item name="jobTitleId" label={t('field.jobTitle')}>
              <JobTitleSelect />
            </Form.Item>
            <Form.Item name="gradeId" label={t('field.grade')}>
              <GradeSelect />
            </Form.Item>
            <Form.Item name="managerEmploymentId" label={t('field.manager')}>
              <EmployeeSelect />
            </Form.Item>
            <Typography.Text type="secondary">{t('transfer.salaryHint')}</Typography.Text>
            <Form.Item name="payBasis" label={t('field.payBasis')}>
              <Select options={[{ value: 'GROSS', label: 'GROSS' }, { value: 'NET', label: 'NET' }]} />
            </Form.Item>
            <Form.Item name="baseSalaryAmount" label={t('field.baseSalary')}>
              <InputNumber min={0} style={{ width: '100%' }} />
            </Form.Item>
            {payBasis === 'NET' ? (
              <Form.Item name="agreedNetAmount" label={t('field.agreedNet')}>
                <InputNumber min={0} style={{ width: '100%' }} />
              </Form.Item>
            ) : null}
            <Form.Item name="signatoryName" label={t('field.signatoryName')}>
              <Input />
            </Form.Item>
            <Form.Item name="signatoryTitle" label={t('field.signatoryTitle')}>
              <Input />
            </Form.Item>
          </Form>
        ) : null}
      </Space>
    </Drawer>
  );
}
