import { useState } from 'react';
import {
  Alert,
  Button,
  Form,
  Input,
  InputNumber,
  Radio,
  Select,
  Skeleton,
  Space,
  Table,
  Typography,
  Upload,
  type UploadFile,
} from 'antd';
import { UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { isProblem, type UUID } from '@/shared/api';
import { DescriptionList, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import {
  useApplyInternal,
  useInternalBoardFilterOptions,
  useInternalJob,
  useInternalJobs,
  useOwnEmployments,
  type InternalJobFilter,
  type InternalJobSummary,
  type ScreeningQuestion,
} from './internalBoardApi';
import { NS } from './components';

const isEn = (lang: string | undefined) => !!lang?.startsWith('en');
const title = (j: InternalJobSummary, lang: string | undefined) => (isEn(lang) && j.titleEn ? j.titleEn : j.titleVi);

/**
 * `/recruitment/internal-board` (ESS, BR-REC-015): the open internal job openings, their detail and the apply form
 * (own employment, screening answers, optional CV). Applying twice to one opening is 409 `already-applied`, shown
 * with its own employee-facing message (D-rec-r3-dev1-03); other problems go through `ProblemAlert`.
 *
 * Filters by org unit, location and job level (D-rec-r4-dev2-01) combine with the text search; their options are
 * the distinct values of the openings on the board (`useInternalBoardFilterOptions`), as an employee cannot read
 * Core's org-unit / location lists.
 */
export function InternalBoardPage() {
  const { t, i18n } = useTranslation(NS);
  const [filter, setFilter] = useState<InternalJobFilter>({});
  const [search, setSearch] = useState('');
  const jobs = useInternalJobs(filter);
  const options = useInternalBoardFilterOptions();
  const [openId, setOpenId] = useState<UUID>();
  const set = (patch: Partial<InternalJobFilter>) => setFilter((f) => ({ ...f, ...patch }));
  const filtered = !!(filter.q || filter.orgUnitId || filter.locationId || filter.jobLevel);
  const clear = () => {
    setSearch('');
    setFilter({});
  };

  return (
    <div>
      <PageHeader title={t('board.title')} subTitle={t('board.subTitle')} />
      <Space wrap style={{ marginBottom: 12 }}>
        <Input.Search
          allowClear
          placeholder={t('board.search')}
          aria-label={t('board.search')}
          value={search}
          onChange={(e) => {
            setSearch(e.target.value);
            // the clear icon changes the value to '' without a search
            if (!e.target.value) set({ q: undefined });
          }}
          onSearch={(v) => set({ q: v.trim() || undefined })}
          style={{ width: 320 }}
        />
        <Select
          allowClear
          showSearch
          optionFilterProp="label"
          placeholder={t('board.allOrgUnits')}
          aria-label={t('board.filterOrgUnit')}
          value={filter.orgUnitId}
          onChange={(v?: string) => set({ orgUnitId: v })}
          options={options.data?.orgUnits ?? []}
          loading={options.isLoading}
          style={{ width: 220 }}
        />
        <Select
          allowClear
          showSearch
          optionFilterProp="label"
          placeholder={t('board.allLocations')}
          aria-label={t('board.filterLocation')}
          value={filter.locationId}
          onChange={(v?: string) => set({ locationId: v })}
          options={options.data?.locations ?? []}
          loading={options.isLoading}
          style={{ width: 200 }}
        />
        <Select
          allowClear
          showSearch
          optionFilterProp="label"
          placeholder={t('board.allJobLevels')}
          aria-label={t('board.filterJobLevel')}
          value={filter.jobLevel}
          onChange={(v?: string) => set({ jobLevel: v })}
          options={options.data?.jobLevels ?? []}
          loading={options.isLoading}
          style={{ width: 160 }}
        />
        {filtered ? <Button onClick={clear}>{t('board.clearFilters')}</Button> : null}
      </Space>
      {jobs.error ? <ProblemAlert error={jobs.error} style={{ marginBottom: 12 }} /> : null}
      <Table<InternalJobSummary>
        rowKey="id"
        size="middle"
        loading={jobs.isLoading}
        dataSource={jobs.data ?? []}
        locale={{ emptyText: filtered ? t('board.noMatch') : t('board.empty') }}
        columns={[
          { title: t('board.code'), dataIndex: 'code', width: 120 },
          {
            title: t('board.job'),
            render: (_, j) => (
              <Typography.Link onClick={() => setOpenId(j.id)}>{title(j, i18n.language)}</Typography.Link>
            ),
          },
          { title: t('board.orgUnit'), dataIndex: 'orgUnitName' },
          { title: t('board.location'), dataIndex: 'locationName' },
          { title: t('board.jobLevel'), dataIndex: 'jobLevelCode', width: 110 },
          { title: t('board.vacancies'), dataIndex: 'vacancies', width: 100 },
          { title: t('board.validThrough'), render: (_, j) => (j.validThrough ? formatDate(j.validThrough) : '') },
          {
            title: '',
            width: 120,
            render: (_, j) => (
              <Button size="small" onClick={() => setOpenId(j.id)}>
                {t('board.view')}
              </Button>
            ),
          },
        ]}
      />
      {openId ? <JobDrawer key={openId} id={openId} onClose={() => setOpenId(undefined)} /> : null}
    </div>
  );
}

interface ApplyValues {
  employmentId?: UUID;
  answers?: Record<string, unknown>;
}

function JobDrawer({ id, onClose }: { id: UUID; onClose: () => void }) {
  const { t, i18n } = useTranslation(NS);
  const feedback = useFeedback();
  const detail = useInternalJob(id);
  const own = useOwnEmployments();
  const apply = useApplyInternal();
  const [form] = Form.useForm<ApplyValues>();
  const [cv, setCv] = useState<UploadFile[]>([]);
  const en = isEn(i18n.language);
  const job = detail.data?.job;
  const questions = detail.data?.screeningQuestions ?? [];
  const alreadyApplied = isProblem(apply.error, 'already-applied');
  const noEmployment = own.ready && own.employments.length === 0;

  const submit = () =>
    form
      .validateFields()
      .then((v) => {
        const employmentId = v.employmentId ?? own.employments[0]?.employmentId;
        if (!employmentId) return undefined;
        const screeningAnswers = Object.entries(v.answers ?? {})
          .filter(([, a]) => a !== undefined && a !== null && a !== '')
          .map(([code, answer]) => ({ code, answer }));
        return apply
          .mutateAsync({ id, form: { employmentId, screeningAnswers }, cv: (cv[0]?.originFileObj as File | undefined) ?? null })
          .then(() => {
            feedback.done(t('board.applied'));
            onClose();
          });
      })
      .catch(() => undefined);

  return (
    <FormDrawer
      open
      onClose={onClose}
      width={720}
      title={job ? `${job.code} · ${en && job.titleEn ? job.titleEn : job.titleVi}` : t('board.title')}
      submitLabel={t('board.apply')}
      submitting={apply.isPending}
      error={alreadyApplied ? undefined : apply.error}
      onSubmit={() => void submit()}
    >
      {alreadyApplied ? (
        <Alert type="warning" showIcon message={t('board.alreadyApplied')} style={{ marginBottom: 16 }} />
      ) : null}
      {detail.error ? <ProblemAlert error={detail.error} style={{ marginBottom: 16 }} /> : null}
      {noEmployment ? <Alert type="info" showIcon message={t('board.noEmployment')} style={{ marginBottom: 16 }} /> : null}
      {detail.isLoading ? (
        <Skeleton active />
      ) : job ? (
        <>
          <DescriptionList
            column={1}
            items={[
              { label: t('board.orgUnit'), value: job.orgUnitName },
              { label: t('board.location'), value: job.locationName },
              { label: t('board.jobLevel'), value: job.jobLevelCode, hideEmpty: true },
              { label: t('board.salary'), value: job.salaryText, hideEmpty: true },
              { label: t('board.vacancies'), value: job.vacancies },
              { label: t('board.validThrough'), value: job.validThrough ? formatDate(job.validThrough) : null },
            ]}
          />
          <Typography.Title level={5} style={{ marginTop: 16 }}>
            {t('board.description')}
          </Typography.Title>
          <Typography.Paragraph style={{ whiteSpace: 'pre-wrap' }}>
            {(en && detail.data?.jdEn) || detail.data?.jdVi || '—'}
          </Typography.Paragraph>
          {detail.data?.requirements ? (
            <>
              <Typography.Title level={5}>{t('board.requirements')}</Typography.Title>
              <Typography.Paragraph style={{ whiteSpace: 'pre-wrap' }}>{detail.data.requirements}</Typography.Paragraph>
            </>
          ) : null}
        </>
      ) : null}
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        {t('board.applyTitle')}
      </Typography.Title>
      <Form form={form} layout="vertical">
        {own.employments.length > 1 ? (
          <Form.Item name="employmentId" label={t('board.employment')} rules={[{ required: true }]}>
            <Select
              options={own.employments.map((e) => ({
                value: e.employmentId,
                label: [e.employeeNo, e.status].filter(Boolean).join(' · ') || e.employmentId,
              }))}
            />
          </Form.Item>
        ) : null}
        {questions.map((sq) => (
          <Form.Item key={sq.code} name={['answers', sq.code]} label={en && sq.textEn ? sq.textEn : sq.textVi}>
            <AnswerInput question={sq} />
          </Form.Item>
        ))}
        <Form.Item label={t('board.cv')} extra={t('board.cvHint')}>
          <Upload
            maxCount={1}
            accept=".pdf,.doc,.docx,.png,.jpg,.jpeg"
            fileList={cv}
            beforeUpload={(file) => (feedback.uploadAllowed(file) ? false : Upload.LIST_IGNORE)}
            onChange={({ fileList }) => setCv(fileList.slice(-1))}
          >
            <Button icon={<UploadOutlined />}>{t('board.chooseCv')}</Button>
          </Upload>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

/** One screening answer input by question type (`ScreeningRules`: YES_NO, CHOICE, NUMBER, TEXT). */
function AnswerInput({
  question,
  id,
  value,
  onChange,
}: {
  question: ScreeningQuestion;
  id?: string;
  value?: unknown;
  onChange?: (v: unknown) => void;
}) {
  const { t } = useTranslation(NS);
  switch (question.type) {
    case 'YES_NO':
      return (
        <Radio.Group id={id} value={value} onChange={(e) => onChange?.(e.target.value)}>
          <Radio value={true}>{t('board.yes')}</Radio>
          <Radio value={false}>{t('board.no')}</Radio>
        </Radio.Group>
      );
    case 'CHOICE':
      return (
        <Select
          id={id}
          allowClear
          value={value as string | undefined}
          onChange={onChange}
          options={(question.options ?? []).map((o) => ({ value: o, label: o }))}
        />
      );
    case 'NUMBER':
      return <InputNumber id={id} style={{ width: '100%' }} value={value as number | undefined} onChange={onChange} />;
    default:
      return <Input id={id} value={value as string | undefined} onChange={(e) => onChange?.(e.target.value)} />;
  }
}
