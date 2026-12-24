import { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Checkbox,
  DatePicker,
  Drawer,
  Form,
  Input,
  InputNumber,
  List,
  Select,
  Space,
  Switch,
  Table,
  Typography,
} from 'antd';
import { EditOutlined, EyeOutlined, PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { isProblem, type UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { AsOfPicker, DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatValidity, ISO_DATE, localizedName, today } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import { LegalEntitySelect } from '../employer/widgets';
import { useJobTitles } from '../jobCatalogue/queries';
import {
  POSITION_CODE_PATTERN,
  POSITION_STATUSES,
  type Occupancy,
  type Position,
  type PositionAttributes,
  type PositionStatus,
} from './api';
import {
  useChangePosition,
  useCreatePosition,
  useOccupancy,
  usePositionHistory,
  usePositionHolders,
  usePositions,
} from './queries';
import { formatFte, OrgUnitTreeSelect, PositionSelect, PositionStatusTag } from './widgets';
import { POSITIONS_NS } from './i18n';

type Row = Position & { occupancy?: Occupancy };

/**
 * Positions (BR-CORE-022) with their occupancy (BR-CORE-024): budget, filled, vacant and in recruitment per
 * position as of a date. Create, change from a date (budget, unit, reporting line, status) and see the history and
 * the holders.
 */
export function PositionsPage() {
  const { t } = useTranslation(POSITIONS_NS);
  const { t: tc } = useTranslation();
  const [asOf, setAsOf] = useState(today);
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [orgUnitId, setOrgUnitId] = useState<UUID | undefined>();
  const [includeSubtree, setIncludeSubtree] = useState(true);
  const [status, setStatus] = useState<string | undefined>();
  const [q, setQ] = useState('');
  const [form, setForm] = useState<{ position: Position | null } | null>(null);
  const [detail, setDetail] = useState<Position | null>(null);
  const canUpdate = usePermission(P.POSITION_UPDATE);

  const list = usePositions({ asOf, legalEntityId, orgUnitId, includeSubtree, status, q: q.trim() || undefined });
  const occupancy = useOccupancy({ asOf, legalEntityId, orgUnitId });
  const rows: Row[] | undefined = useMemo(() => {
    const byId = new Map((occupancy.data?.rows ?? []).map((o) => [o.positionId, o]));
    return list.data?.map((p) => ({ ...p, occupancy: byId.get(p.id) }));
  }, [list.data, occupancy.data]);
  const totals = occupancy.data;

  return (
    <div>
      <PageHeader title={t('page.title')} subTitle={t('page.subtitle')} />

      <Space wrap style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 12 }}>
        <Space wrap>
          <LegalEntitySelect allowClear style={{ width: 240 }} value={legalEntityId} onChange={setLegalEntityId} />
          <OrgUnitTreeSelect
            allowClear
            asOf={asOf}
            style={{ width: 260 }}
            placeholder={t('page.orgUnit')}
            value={orgUnitId}
            onChange={setOrgUnitId}
            filter={legalEntityId ? (u) => u.legalEntityId === legalEntityId : undefined}
          />
          <Checkbox checked={includeSubtree} onChange={(e) => setIncludeSubtree(e.target.checked)}>
            {t('page.includeSubtree')}
          </Checkbox>
          <Select
            allowClear
            style={{ width: 170 }}
            placeholder={t('page.allStatuses')}
            aria-label={t('field.status')}
            value={status}
            onChange={setStatus}
            options={POSITION_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
          />
          <Input.Search allowClear style={{ width: 240 }} placeholder={t('page.search')} onSearch={setQ} />
          <AsOfPicker value={asOf} onChange={setAsOf} />
        </Space>
        <Space>
          {/* CORE-P2-08: FTE budgets proposed by approved staffing plans */}
          <Link to="/core/positions/headcount-proposals">
            <Button>{t('page.proposals')}</Button>
          </Link>
          <PermissionGate anyOf={P.POSITION_CREATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setForm({ position: null })}>
              {t('page.create')}
            </Button>
          </PermissionGate>
        </Space>
      </Space>

      {totals ? (
        <Typography.Paragraph type="secondary" data-testid="occupancy-totals">
          {t('page.totals', {
            positions: totals.positions,
            budget: formatFte(totals.fteBudget),
            filled: formatFte(totals.filledFte),
            vacant: formatFte(totals.vacantFte),
            recruiting: totals.inRecruitment,
          })}
        </Typography.Paragraph>
      ) : null}

      <DataTable<Row>
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('page.empty') }}
        columns={[
          { title: t('field.code'), dataIndex: 'code', render: (c: string) => <code>{c}</code> },
          { title: t('field.title'), dataIndex: 'title' },
          {
            title: t('field.orgUnit'),
            key: 'orgUnit',
            render: (_: unknown, r: Row) => (r.orgUnitCode ? `${r.orgUnitCode} – ${r.orgUnitName ?? ''}` : '—'),
          },
          { title: t('field.reportsTo'), dataIndex: 'reportsToCode', render: (c?: string | null) => c ?? '—' },
          { title: t('field.fteBudget'), dataIndex: 'fteBudget', align: 'right', render: formatFte },
          {
            title: t('field.filled'),
            key: 'filled',
            align: 'right',
            render: (_: unknown, r: Row) => (
              <Typography.Text type={r.occupancy?.overFilled ? 'danger' : undefined}>
                {formatFte(r.occupancy?.filledFte)}
              </Typography.Text>
            ),
          },
          {
            title: t('field.vacant'),
            key: 'vacant',
            align: 'right',
            render: (_: unknown, r: Row) => formatFte(r.occupancy?.vacantFte),
          },
          {
            title: t('field.inRecruitment'),
            key: 'rec',
            align: 'right',
            render: (_: unknown, r: Row) => r.occupancy?.inRecruitment ?? '—',
          },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PositionStatusTag status={s} /> },
          {
            title: tc('field.actions'),
            key: 'actions',
            render: (_: unknown, r: Row) => (
              <Space>
                <Button
                  size="small"
                  icon={<EyeOutlined />}
                  aria-label={`${tc('action.view')} ${r.code}`}
                  onClick={() => setDetail(r)}
                />
                {canUpdate ? (
                  <Button
                    size="small"
                    icon={<EditOutlined />}
                    aria-label={`${tc('action.edit')} ${r.code}`}
                    onClick={() => setForm({ position: r })}
                  />
                ) : null}
              </Space>
            ),
          },
        ]}
      />

      {form ? <PositionForm position={form.position} asOf={asOf} onClose={() => setForm(null)} /> : null}
      {detail ? <PositionDetail position={detail} asOf={asOf} onClose={() => setDetail(null)} /> : null}
    </div>
  );
}

interface FormValues {
  code?: string;
  date: Dayjs;
  titleOverride?: string | null;
  jobTitleId: UUID;
  orgUnitId: UUID;
  reportsToPositionId?: UUID | null;
  fteBudget: number;
  status: PositionStatus;
  critical?: boolean;
}

/**
 * CORE-P2-32: values a new position starts from, e.g. a staffing-plan line without a position (NO_POSITION). The admin
 * still reviews and saves the form: Core never creates positions by itself.
 */
export interface PositionPrefill {
  code?: string;
  orgUnitId?: UUID | null;
  jobTitleId?: UUID | null;
  /** Grade of the plan line: becomes the grade range (min = max) of the new position. */
  gradeId?: UUID | null;
  fteBudget?: number | null;
  /** The plan reference shown in the form's notice. */
  sourceRef?: string | null;
}

/** Create (`position` null) or change from a date. */
export function PositionForm({
  position,
  asOf,
  onClose,
  prefill,
}: {
  position: Position | null;
  asOf: string;
  onClose: () => void;
  prefill?: PositionPrefill;
}) {
  const { t } = useTranslation(POSITIONS_NS);
  const { i18n } = useTranslation();
  const fb = useFeedback();
  const [form] = Form.useForm<FormValues>();
  const create = useCreatePosition();
  const change = useChangePosition();
  const mutation = position ? change : create;
  const jobTitles = useJobTitles({});

  const submit = async () => {
    let v: FormValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const attributes: PositionAttributes = {
      titleOverride: v.titleOverride?.trim() || null,
      jobTitleId: v.jobTitleId,
      orgUnitId: v.orgUnitId,
      reportsToPositionId: v.reportsToPositionId ?? null,
      // unit-scoped attributes the form does not edit are kept as they are
      locationId: position?.locationId ?? null,
      costCentreId: position?.costCentreId ?? null,
      gradeMinId: position ? (position.gradeMinId ?? null) : (prefill?.gradeId ?? null),
      gradeMaxId: position ? (position.gradeMaxId ?? null) : (prefill?.gradeId ?? null),
      fteBudget: v.fteBudget,
      status: v.status,
      critical: !!v.critical,
    };
    try {
      if (position) {
        await change.mutateAsync({
          id: position.id,
          body: { effectiveFrom: v.date.format(ISO_DATE), attributes, version: position.version },
        });
        fb.saved();
      } else {
        await create.mutateAsync({ code: v.code!.trim(), validFrom: v.date.format(ISO_DATE), attributes });
        fb.created();
      }
      onClose();
    } catch (error) {
      if (isProblem(error, 'validation-failed') && error.problem.errors?.length) {
        form.setFields(
          error.problem.errors.map((e) => ({
            name: e.field.replace(/^attributes\./, '') as keyof FormValues,
            errors: [e.message],
          })),
        );
      }
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={position ? t('page.edit', { code: position.code }) : t('page.create')}
      onSubmit={() => void submit()}
      submitting={mutation.isPending}
      error={mutation.error}
      width={560}
    >
      <Form<FormValues>
        form={form}
        layout="vertical"
        initialValues={
          position
            ? {
                date: dayjs(asOf),
                titleOverride: position.titleOverride,
                jobTitleId: position.jobTitleId,
                orgUnitId: position.orgUnitId,
                reportsToPositionId: position.reportsToPositionId,
                fteBudget: Number(position.fteBudget),
                status: position.status as PositionStatus,
                critical: position.critical,
              }
            : {
                date: dayjs(asOf),
                fteBudget: prefill?.fteBudget ?? 1,
                status: 'ACTIVE',
                critical: false,
                code: prefill?.code,
                orgUnitId: prefill?.orgUnitId ?? undefined,
                jobTitleId: prefill?.jobTitleId ?? undefined,
              }
        }
      >
        {!position && prefill ? (
          <Alert
            type="info"
            showIcon
            style={{ marginBottom: 12 }}
            data-testid="position-prefill-notice"
            message={t('page.prefilled', { ref: prefill.sourceRef ?? '' })}
            description={prefill.gradeId ? t('page.prefilledGrade') : undefined}
          />
        ) : null}
        {position ? null : (
          <Form.Item
            name="code"
            label={t('field.code')}
            rules={[
              { required: true, whitespace: true, message: t('validation.codeRequired') },
              { pattern: POSITION_CODE_PATTERN, message: t('validation.codeInvalid') },
            ]}
          >
            <Input maxLength={40} />
          </Form.Item>
        )}
        <Form.Item
          name="date"
          label={position ? t('field.effectiveFrom') : t('field.validFrom')}
          rules={[{ required: true, message: t('validation.effectiveFromRequired') }]}
        >
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="jobTitleId" label={t('field.jobTitle')} rules={[{ required: true, message: t('validation.jobTitleRequired') }]}>
          <Select
            showSearch
            optionFilterProp="label"
            loading={jobTitles.isLoading}
            options={(jobTitles.data ?? []).map((j) => ({ value: j.id, label: `${j.code} – ${localizedName(j, i18n.language)}` }))}
          />
        </Form.Item>
        <Form.Item name="titleOverride" label={t('field.titleOverride')}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="orgUnitId" label={t('field.orgUnit')} rules={[{ required: true, message: t('validation.orgUnitRequired') }]}>
          <OrgUnitTreeSelect asOf={asOf} />
        </Form.Item>
        <Form.Item name="reportsToPositionId" label={t('field.reportsTo')}>
          <PositionSelect allowClear asOf={asOf} exclude={position?.id} />
        </Form.Item>
        <Space size="large" wrap>
          <Form.Item name="fteBudget" label={t('field.fteBudget')} rules={[{ required: true, message: t('validation.fteRequired') }]}>
            <InputNumber min={0} max={9999.99} step={0.5} precision={2} />
          </Form.Item>
          <Form.Item name="status" label={t('field.status')}>
            <Select
              style={{ width: 180 }}
              options={POSITION_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
            />
          </Form.Item>
          <Form.Item name="critical" label={t('field.critical')} valuePropName="checked">
            <Switch />
          </Form.Item>
        </Space>
      </Form>
    </FormDrawer>
  );
}

function PositionDetail({ position, asOf, onClose }: { position: Position; asOf: string; onClose: () => void }) {
  const { t } = useTranslation(POSITIONS_NS);
  const { t: tc } = useTranslation();
  const history = usePositionHistory(position.id);
  const holders = usePositionHolders(position.id, asOf);
  return (
    <Drawer open onClose={onClose} width={640} title={t('page.detail', { code: position.code })}>
      <Typography.Title level={5}>{t('page.holders')}</Typography.Title>
      {holders.error ? <Alert type="error" message={tc('error.generic')} /> : null}
      <List
        size="small"
        loading={holders.isLoading}
        locale={{ emptyText: t('page.noHolders') }}
        dataSource={holders.data ?? []}
        renderItem={(h) => (
          <List.Item>
            <Space>
              <span>{h.displayName ?? h.employeeNo}</span>
              {h.employeeNo ? <code>{h.employeeNo}</code> : null}
              <span>{formatFte(h.fte)} FTE</span>
            </Space>
          </List.Item>
        )}
      />
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        {t('page.history')}
      </Typography.Title>
      <Table<Position>
        size="small"
        rowKey="versionId"
        pagination={false}
        loading={history.isLoading}
        dataSource={history.data ?? []}
        columns={[
          {
            title: t('field.validity'),
            key: 'validity',
            render: (_: unknown, v) => formatValidity(v.validFrom, v.validTo, tc('common.openEnded')),
          },
          { title: t('field.orgUnit'), dataIndex: 'orgUnitCode' },
          { title: t('field.fteBudget'), dataIndex: 'fteBudget', render: formatFte },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PositionStatusTag status={s} /> },
        ]}
      />
    </Drawer>
  );
}
