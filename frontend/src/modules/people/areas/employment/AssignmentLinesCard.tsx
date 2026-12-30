import { useEffect, useState } from 'react';
import { Alert, Button, Card, Checkbox, DatePicker, Form, Input, Select, Space, Tag, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, FormDrawer, MoneyInput, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatMoney } from '@/shared/format';
import { applyFieldErrors, LegalEntityName, LegalEntitySelect, OrgUnitName, toIsoDate, type ProfileTabProps } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import type { AssignmentChangeResult, AssignmentLineView, AssignmentView } from './api';
import { AssignmentFields, attributesFrom, toAttributes, type AttributesFormValues } from './AssignmentFields';
import {
  useAssignmentLines,
  useEndAssignmentLine,
  useRequestConcurrentLine,
  useRequestSecondment,
  useUpdateLineAllowance,
} from './queries';
import './i18n';

const NS = 'people-employment';

/** The version of a line in force today, else its latest one. */
function currentVersion(l: AssignmentLineView, on: string): AssignmentView | undefined {
  return l.versions.find((v) => v.validFrom <= on && (!v.validTo || v.validTo > on)) ?? l.versions[l.versions.length - 1];
}

/** Inclusive last day from an exclusive `validTo`. */
const lastDayOf = (validTo?: string | null) => (validTo ? dayjs(validTo).subtract(1, 'day').format('YYYY-MM-DD') : null);

type Drawer =
  | { kind: 'concurrent'; line?: AssignmentLineView }
  | { kind: 'secondment' }
  | { kind: 'end'; line: AssignmentLineView }
  | { kind: 'allowance'; line: AssignmentLineView }
  | null;

/**
 * Concurrent positions (kiêm nhiệm, BR-PPL-033) and secondments (biệt phái, BR-PPL-034) of an employment: separate
 * assignment lines next to the primary one. New lines and changes go through the reason's approval and issue a
 * decision; a line is ended early with a reason; the concurrent allowance needs hr.compensation.update.
 */
export function AssignmentLinesCard({ employmentId, profile }: ProfileTabProps) {
  const { t: te } = useTranslation(NS);
  const { t: tp } = useTranslation('people');
  const { t } = useTranslation();
  const query = useAssignmentLines(employmentId);
  const [drawer, setDrawer] = useState<Drawer>(null);
  const [lastResult, setLastResult] = useState<AssignmentChangeResult | null>(null);
  const canUpdate = usePermission(P.ASSIGNMENT_UPDATE);
  const canPay = usePermission(P.COMPENSATION_UPDATE);
  const todayIso = dayjs().format('YYYY-MM-DD');
  const legalEntityId = profile.employment.legalEntityId ?? '';
  const close = () => setDrawer(null);

  return (
    <Card
      size="small"
      title={te('lines.title')}
      extra={
        <PermissionGate anyOf={P.ASSIGNMENT_UPDATE}>
          <Space wrap>
            <Button icon={<PlusOutlined />} onClick={() => setDrawer({ kind: 'concurrent' })}>
              {te('lines.addConcurrent')}
            </Button>
            <Button icon={<PlusOutlined />} onClick={() => setDrawer({ kind: 'secondment' })}>
              {te('lines.addSecondment')}
            </Button>
          </Space>
        </PermissionGate>
      }
    >
      {lastResult ? (
        <Alert
          closable
          showIcon
          onClose={() => setLastResult(null)}
          style={{ marginBottom: 12 }}
          type={lastResult.warnings.length > 0 ? 'warning' : lastResult.status === 'PENDING_APPROVAL' ? 'info' : 'success'}
          message={
            <Space wrap>
              {te(`assignments.status.${lastResult.status}`, { defaultValue: lastResult.status })}
              {lastResult.decisionId ? (
                <Link to="/people/decisions/$decisionId" params={{ decisionId: lastResult.decisionId }}>
                  {te('assignments.decisionIssued', { no: lastResult.decisionNo ?? '' })}
                </Link>
              ) : null}
            </Space>
          }
          description={
            lastResult.warnings.length > 0 ? (
              <ul style={{ margin: 0, paddingLeft: 16 }}>
                {lastResult.warnings.map((w) => (
                  <li key={w.code}>{te(`errors.${w.code}`, { defaultValue: w.message })}</li>
                ))}
              </ul>
            ) : undefined
          }
        />
      ) : null}
      <DataTable<AssignmentLineView>
        size="small"
        rowKey="assignmentKey"
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: te('lines.empty') }}
        columns={[
          { title: te('assignments.type'), dataIndex: 'assignmentType', render: (x: string) => <Tag>{te(`assignments.types.${x}`, { defaultValue: x })}</Tag> },
          { title: tp('common.orgUnit'), key: 'ou', render: (_, l) => <OrgUnitName id={currentVersion(l, todayIso)?.orgUnitId} /> },
          { title: tp('common.fte'), key: 'fte', render: (_, l) => currentVersion(l, todayIso)?.fte ?? '—' },
          { title: te('lines.from'), key: 'from', render: (_, l) => formatDate(l.versions[0]?.validFrom) },
          {
            title: te('lines.to'),
            key: 'to',
            render: (_, l) => {
              const last = l.versions[l.versions.length - 1];
              return last?.validTo ? formatDate(lastDayOf(last.validTo)) : t('common.openEnded');
            },
          },
          {
            title: te('lines.host'),
            key: 'host',
            render: (_, l) =>
              l.assignmentType === 'SECONDMENT' ? (
                <Space direction="vertical" size={0}>
                  <LegalEntityName id={l.hostLegalEntityId} />
                  <Typography.Text type="secondary">
                    {te('lines.payingShort')}: <LegalEntityName id={l.payingLegalEntityId} />
                    {l.costRecharge ? ` · ${te('lines.costRecharge')}` : ''}
                  </Typography.Text>
                </Space>
              ) : null,
          },
          {
            title: te('lines.allowance'),
            key: 'allowance',
            render: (_, l) =>
              l.assignmentType !== 'CONCURRENT'
                ? null
                : !l.allowanceVisible
                  ? <Typography.Text type="secondary">{te('lines.hidden')}</Typography.Text>
                  : l.allowanceAmount !== null && l.allowanceAmount !== undefined
                    ? `${l.allowanceComponentCode ?? ''} ${formatMoney(l.allowanceAmount, l.allowanceCurrencyCode ?? 'VND')}`.trim()
                    : '—',
          },
          {
            title: te('assignments.decision'),
            key: 'decision',
            render: (_, l) => {
              const v = currentVersion(l, todayIso);
              return v?.decisionId ? (
                <Link to="/people/decisions/$decisionId" params={{ decisionId: v.decisionId }}>
                  {v.decisionNo ?? tp('common.viewDecision')}
                </Link>
              ) : null;
            },
          },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, l) => {
              const last = l.versions[l.versions.length - 1];
              const open = !last?.validTo || last.validTo > todayIso;
              return (
                <Space size={0} wrap>
                  {canUpdate && l.assignmentType === 'CONCURRENT' && open ? (
                    <Button type="link" size="small" onClick={() => setDrawer({ kind: 'concurrent', line: l })}>
                      {te('lines.change')}
                    </Button>
                  ) : null}
                  {canPay && l.assignmentType === 'CONCURRENT' ? (
                    <Button type="link" size="small" onClick={() => setDrawer({ kind: 'allowance', line: l })}>
                      {te('lines.editAllowance')}
                    </Button>
                  ) : null}
                  {canUpdate && open ? (
                    <Button type="link" size="small" danger onClick={() => setDrawer({ kind: 'end', line: l })}>
                      {te('lines.end')}
                    </Button>
                  ) : null}
                </Space>
              );
            },
          },
        ]}
      />

      <ConcurrentDrawer
        open={drawer?.kind === 'concurrent'}
        line={drawer?.kind === 'concurrent' ? drawer.line : undefined}
        onClose={close}
        employmentId={employmentId}
        legalEntityId={legalEntityId}
        base={profile.primaryAssignment}
        canPay={canPay}
        onDone={setLastResult}
      />
      <SecondmentDrawer
        open={drawer?.kind === 'secondment'}
        onClose={close}
        employmentId={employmentId}
        homeLegalEntityId={legalEntityId}
        onDone={setLastResult}
      />
      <EndLineDrawer line={drawer?.kind === 'end' ? drawer.line : null} onClose={close} employmentId={employmentId} />
      <AllowanceDrawer line={drawer?.kind === 'allowance' ? drawer.line : null} onClose={close} employmentId={employmentId} />
    </Card>
  );
}

// ------------------------------------------------------------------------------------------------ concurrent

interface ConcurrentValues {
  effectiveDate: Dayjs;
  endDate?: Dayjs | null;
  attributes: AttributesFormValues;
  allowanceComponentCode?: string;
  allowanceAmount?: number | null;
  signatoryName?: string;
  signatoryTitle?: string;
  comment?: string;
}

function ConcurrentDrawer({
  open,
  line,
  onClose,
  employmentId,
  legalEntityId,
  base,
  canPay,
  onDone,
}: {
  open: boolean;
  /** Set = change this concurrent line from a date; unset = a new line. */
  line?: AssignmentLineView;
  onClose: () => void;
  employmentId: UUID;
  legalEntityId: UUID;
  base?: { managerEmploymentId?: UUID | null } | null;
  canPay: boolean;
  onDone: (r: AssignmentChangeResult) => void;
}) {
  const { t: te } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<ConcurrentValues>();
  const request = useRequestConcurrentLine(employmentId);
  const changing = !!line;

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    request.reset();
    const from = line ? line.versions[line.versions.length - 1] : null;
    form.setFieldsValue({
      effectiveDate: dayjs().add(1, 'day'),
      attributes: (from ? attributesFrom(from) : { ...attributesFrom(null), fte: 0.5, managerEmploymentId: base?.managerEmploymentId ?? undefined }) as AttributesFormValues,
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, line, form]);

  const submit = async () => {
    let v: ConcurrentValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const amount = !changing && canPay && v.allowanceAmount !== null && v.allowanceAmount !== undefined ? v.allowanceAmount : null;
    try {
      const r = await request.mutateAsync({
        effectiveDate: toIsoDate(v.effectiveDate) as string,
        endDate: changing ? null : toIsoDate(v.endDate),
        assignmentKey: line?.assignmentKey ?? null,
        attributes: toAttributes(v.attributes),
        allowanceComponentCode: amount !== null ? v.allowanceComponentCode?.trim() || null : null,
        allowanceAmount: amount,
        signatoryName: v.signatoryName?.trim() || null,
        signatoryTitle: v.signatoryTitle?.trim() || null,
        comment: v.comment?.trim() || null,
      });
      fb.done(te(`assignments.status.${r.status}`, { defaultValue: r.status }));
      onDone(r);
      onClose();
    } catch (error) {
      applyFieldErrors(form, error);
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={changing ? te('lines.changeTitle') : te('lines.concurrentTitle')}
      onSubmit={() => void submit()}
      submitting={request.isPending}
      error={request.error}
      width={640}
    >
      <Alert type="info" showIcon message={te('lines.concurrentHint')} style={{ marginBottom: 16 }} />
      <Form<ConcurrentValues> form={form} layout="vertical">
        <Space wrap>
          <Form.Item name="effectiveDate" label={te('assignments.effectiveDate')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          {changing ? null : (
            <Form.Item
              name="endDate"
              label={te('lines.endDateOptional')}
              dependencies={['effectiveDate']}
              rules={[
                ({ getFieldValue }) => ({
                  validator: (_, d: Dayjs | null | undefined) => {
                    const from = getFieldValue('effectiveDate') as Dayjs | undefined;
                    return !d || !from || !d.isBefore(from, 'day') ? Promise.resolve() : Promise.reject(new Error(te('errors.invalid-period')));
                  },
                }),
              ]}
            >
              <DatePicker format={DATE_FORMAT} />
            </Form.Item>
          )}
        </Space>
        <AssignmentFields legalEntityId={legalEntityId} employmentId={employmentId} />
        {!changing && canPay ? (
          <Space wrap align="start">
            <Form.Item
              name="allowanceComponentCode"
              label={te('lines.allowanceComponent')}
              dependencies={['allowanceAmount']}
              rules={[
                { max: 64 },
                ({ getFieldValue }) => ({
                  validator: (_, c: string | undefined) =>
                    getFieldValue('allowanceAmount') === null || getFieldValue('allowanceAmount') === undefined || c?.trim()
                      ? Promise.resolve()
                      : Promise.reject(new Error(te('lines.componentRequired'))),
                }),
              ]}
            >
              <Input placeholder="ALW_CONCURRENT" />
            </Form.Item>
            <Form.Item name="allowanceAmount" label={te('lines.allowanceAmount')}>
              <MoneyInput currency="VND" />
            </Form.Item>
          </Space>
        ) : null}
        <Space wrap>
          <Form.Item name="signatoryName" label={te('assignments.signatoryName')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="signatoryTitle" label={te('assignments.signatoryTitle')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
        </Space>
        <Form.Item name="comment" label={te('assignments.comment')} rules={[{ max: 2000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ secondment

interface SecondmentValues {
  effectiveDate: Dayjs;
  endDate: Dayjs;
  hostLegalEntityId: UUID;
  payingLegalEntityId?: UUID | null;
  costRecharge?: boolean;
  attributes: AttributesFormValues;
  signatoryName?: string;
  signatoryTitle?: string;
  comment?: string;
}

function SecondmentDrawer({
  open,
  onClose,
  employmentId,
  homeLegalEntityId,
  onDone,
}: {
  open: boolean;
  onClose: () => void;
  employmentId: UUID;
  homeLegalEntityId: UUID;
  onDone: (r: AssignmentChangeResult) => void;
}) {
  const { t: te } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<SecondmentValues>();
  const request = useRequestSecondment(employmentId);
  const host = Form.useWatch('hostLegalEntityId', form);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    request.reset();
    form.setFieldsValue({ effectiveDate: dayjs().add(1, 'day'), costRecharge: false, attributes: attributesFrom(null) as AttributesFormValues });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: SecondmentValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const r = await request.mutateAsync({
        effectiveDate: toIsoDate(v.effectiveDate) as string,
        endDate: toIsoDate(v.endDate) as string,
        hostLegalEntityId: v.hostLegalEntityId,
        payingLegalEntityId: v.payingLegalEntityId || homeLegalEntityId || null,
        costRecharge: !!v.costRecharge,
        attributes: toAttributes(v.attributes),
        signatoryName: v.signatoryName?.trim() || null,
        signatoryTitle: v.signatoryTitle?.trim() || null,
        comment: v.comment?.trim() || null,
      });
      fb.done(te(`assignments.status.${r.status}`, { defaultValue: r.status }));
      onDone(r);
      onClose();
    } catch (error) {
      applyFieldErrors(form, error);
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={te('lines.secondmentTitle')}
      onSubmit={() => void submit()}
      submitting={request.isPending}
      error={request.error}
      width={640}
    >
      <Alert type="info" showIcon message={te('lines.secondmentHint')} style={{ marginBottom: 16 }} />
      <Form<SecondmentValues> form={form} layout="vertical">
        <Space wrap>
          <Form.Item name="effectiveDate" label={te('assignments.effectiveDate')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item
            name="endDate"
            label={te('lines.endDate')}
            dependencies={['effectiveDate']}
            rules={[
              { required: true, message: te('errors.secondment-end-required') },
              ({ getFieldValue }) => ({
                validator: (_, d: Dayjs | null | undefined) => {
                  const from = getFieldValue('effectiveDate') as Dayjs | undefined;
                  return !d || !from || !d.isBefore(from, 'day') ? Promise.resolve() : Promise.reject(new Error(te('errors.secondment-end-required')));
                },
              }),
            ]}
          >
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
        </Space>
        <Form.Item
          name="hostLegalEntityId"
          label={te('lines.hostLegalEntity')}
          rules={[
            { required: true, message: te('errors.host-legal-entity-required') },
            { validator: (_, v) => (v && v === homeLegalEntityId ? Promise.reject(new Error(te('errors.host-legal-entity-required'))) : Promise.resolve()) },
          ]}
        >
          <LegalEntitySelect
            onChange={(v) => {
              form.setFieldsValue({ hostLegalEntityId: v, attributes: { ...form.getFieldValue('attributes'), orgUnitId: undefined, locationId: undefined, costCentreId: undefined, costSplit: [] } });
              const paying = form.getFieldValue('payingLegalEntityId');
              if (paying && paying !== homeLegalEntityId) form.setFieldsValue({ payingLegalEntityId: undefined });
            }}
          />
        </Form.Item>
        <Space wrap align="start">
          <Form.Item name="payingLegalEntityId" label={te('lines.payingLegalEntity')} extra={te('lines.payingHint')}>
            <Select
              allowClear
              style={{ minWidth: 260 }}
              placeholder={<LegalEntityName id={homeLegalEntityId} />}
              options={[
                { value: homeLegalEntityId, label: <>{te('lines.home')}: <LegalEntityName id={homeLegalEntityId} /></> },
                ...(host ? [{ value: host, label: <>{te('lines.hostShort')}: <LegalEntityName id={host} /></> }] : []),
              ]}
            />
          </Form.Item>
          <Form.Item name="costRecharge" valuePropName="checked" label=" ">
            <Checkbox>{te('lines.costRecharge')}</Checkbox>
          </Form.Item>
        </Space>
        {host ? (
          <AssignmentFields legalEntityId={host} employmentId={employmentId} />
        ) : (
          <Typography.Paragraph type="secondary">{te('lines.pickHostFirst')}</Typography.Paragraph>
        )}
        <Space wrap>
          <Form.Item name="signatoryName" label={te('assignments.signatoryName')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="signatoryTitle" label={te('assignments.signatoryTitle')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
        </Space>
        <Form.Item name="comment" label={te('assignments.comment')} rules={[{ max: 2000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ end / allowance

function EndLineDrawer({ line, onClose, employmentId }: { line: AssignmentLineView | null; onClose: () => void; employmentId: UUID }) {
  const { t: te } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ lastDay: Dayjs; reason: string }>();
  const end = useEndAssignmentLine(employmentId);

  useEffect(() => {
    if (!line) return;
    form.resetFields();
    end.reset();
    form.setFieldsValue({ lastDay: dayjs() });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [line, form]);

  const submit = async () => {
    if (!line) return;
    let v: { lastDay: Dayjs; reason: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await end.mutateAsync({ assignmentKey: line.assignmentKey, body: { lastDay: toIsoDate(v.lastDay) as string, reason: v.reason.trim() } });
      fb.done(te('lines.ended'));
      onClose();
    } catch (error) {
      applyFieldErrors(form, error);
    }
  };

  return (
    <FormDrawer open={line !== null} onClose={onClose} title={te('lines.endTitle')} onSubmit={() => void submit()} submitting={end.isPending} error={end.error} width={440}>
      {line ? <Typography.Paragraph>{te(`assignments.types.${line.assignmentType}`)}</Typography.Paragraph> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="lastDay" label={te('lines.lastDay')} rules={[{ required: true }]}>
          <DatePicker format={DATE_FORMAT} />
        </Form.Item>
        <Form.Item name="reason" label={te('assignments.reason')} rules={[{ required: true, whitespace: true, message: te('errors.reason-required') }, { max: 1000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function AllowanceDrawer({ line, onClose, employmentId }: { line: AssignmentLineView | null; onClose: () => void; employmentId: UUID }) {
  const { t: te } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ componentCode?: string; amount?: number | null }>();
  const update = useUpdateLineAllowance(employmentId);

  useEffect(() => {
    if (!line) return;
    form.resetFields();
    update.reset();
    form.setFieldsValue({ componentCode: line.allowanceComponentCode ?? undefined, amount: line.allowanceAmount ?? undefined });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [line, form]);

  const submit = async () => {
    if (!line) return;
    let v: { componentCode?: string; amount?: number | null };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const amount = v.amount === undefined || v.amount === null ? null : v.amount;
    try {
      await update.mutateAsync({ assignmentKey: line.assignmentKey, body: { componentCode: amount === null ? null : v.componentCode?.trim() || null, amount } });
      fb.done(te('lines.allowanceSaved'));
      onClose();
    } catch (error) {
      applyFieldErrors(form, error);
    }
  };

  return (
    <FormDrawer open={line !== null} onClose={onClose} title={te('lines.allowanceTitle')} onSubmit={() => void submit()} submitting={update.isPending} error={update.error} width={440}>
      <Alert type="info" showIcon message={te('lines.allowanceHint')} style={{ marginBottom: 16 }} />
      <Form form={form} layout="vertical">
        <Form.Item
          name="componentCode"
          label={te('lines.allowanceComponent')}
          dependencies={['amount']}
          rules={[
            { max: 64 },
            ({ getFieldValue }) => ({
              validator: (_, c: string | undefined) =>
                getFieldValue('amount') === null || getFieldValue('amount') === undefined || c?.trim()
                  ? Promise.resolve()
                  : Promise.reject(new Error(te('lines.componentRequired'))),
            }),
          ]}
        >
          <Input placeholder="ALW_CONCURRENT" />
        </Form.Item>
        <Form.Item name="amount" label={te('lines.allowanceAmount')}>
          <MoneyInput currency={line?.allowanceCurrencyCode ?? 'VND'} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
