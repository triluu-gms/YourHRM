import { useState } from 'react';
import { Alert, Button, DatePicker, Drawer, Form, Input, InputNumber, Modal, Select, Space, Tag, Typography } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { Dayjs } from 'dayjs';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { PeoplePermissions as P } from '../../permissions';
import { HANDOFF_STATUSES, handoffApi, type AcceptBody, type Handoff, type HandoffStatus } from './api';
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
  return body;
}

/** Recruitment hand-offs waiting for HR (BR-PPL-050..053): accept into a pre-hire, reject, close a review. */
export function HireHandoffsPage() {
  const { t } = useTranslation(HANDOFFS_NS);
  const fb = useFeedback();
  const qc = useQueryClient();
  const [status, setStatus] = useState<HandoffStatus | undefined>('RECEIVED');
  const [accepting, setAccepting] = useState<Handoff | null>(null);
  const [rejecting, setRejecting] = useState<Handoff | null>(null);
  const query = useQuery({ queryKey: keys.list(status), queryFn: () => handoffApi.list(status) });
  const refresh = () => qc.invalidateQueries({ queryKey: keys.all });

  const reviewDone = useMutation({
    mutationFn: (id: UUID) => handoffApi.reviewDone(id),
    onSuccess: () => {
      fb.done(t('reviewed'));
      void refresh();
    },
    onError: (e) => fb.failed(e),
  });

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
                  {h.status === 'RECEIVED' ? (
                    <Button size="small" danger onClick={() => setRejecting(h)}>
                      {t('reject.action')}
                    </Button>
                  ) : null}
                  {h.needsReview ? (
                    <Button size="small" loading={reviewDone.isPending} onClick={() => reviewDone.mutate(h.hireId)}>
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
  const [form] = Form.useForm<AcceptForm>();
  const payBasis = Form.useWatch('payBasis', form);
  const accept = useMutation({
    mutationFn: (body: AcceptBody) => handoffApi.accept(handoff.hireId, body),
    onSuccess: (r) => {
      fb.done(t('accept.done', { employeeNo: r.hire.employeeNo }));
      onDone();
    },
    onError: (e) => fb.failed(e),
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
