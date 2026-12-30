import { useEffect, useState } from 'react';
import {
  AutoComplete,
  Alert,
  Button,
  Card,
  Checkbox,
  Form,
  Input,
  InputNumber,
  Result,
  Select,
  Skeleton,
  Space,
  Switch,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import { ArrowDownOutlined, ArrowUpOutlined, DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { isProblem, type UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { applyFieldErrors, EmployeeCategorySelect, LegalEntityName, LegalEntitySelect } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import {
  BUILTIN_OWNERS,
  CHECKLIST_EVENTS,
  TASK_CATEGORIES,
  type ChecklistEvent,
  type ChecklistTemplateView,
  type TaskCategory,
  type TaskProblem,
} from './api';
import { CHECKLISTS_NS } from './i18n';
import { useChecklistTemplate, useChecklistTemplates, useSaveChecklistTemplate } from './queries';

/** Owner role as a label: the built-ins translated, a Core role code as is. */
export function useOwnerLabel() {
  const { t } = useTranslation(CHECKLISTS_NS);
  return (code?: string | null) => (code ? t(`owner.${code}`, { defaultValue: code }) : '—');
}

/** Checklist templates (BR-PPL-060): per event, legal entity and employee category, each with its tasks. */
export function ChecklistTemplatesPage() {
  const { t } = useTranslation(CHECKLISTS_NS);
  const [eventType, setEventType] = useState<ChecklistEvent | undefined>();
  const query = useChecklistTemplates(eventType);
  const navigate = useNavigate();

  return (
    <div>
      <PageHeader
        title={t('templates.title')}
        breadcrumb={[{ label: t('title'), to: '/people/checklists' }, { label: t('templates.title') }]}
        extra={
          <PermissionGate anyOf={P.CHECKLIST_TEMPLATE_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => void navigate({ to: '/people/checklist-templates/$templateId', params: { templateId: 'new' } })}>
              {t('templates.new')}
            </Button>
          </PermissionGate>
        }
      >
        <Select<ChecklistEvent>
          allowClear
          aria-label={t('field.event')}
          placeholder={t('allEvents')}
          style={{ width: 200 }}
          value={eventType}
          onChange={setEventType}
          options={CHECKLIST_EVENTS.map((e) => ({ value: e, label: t(`event.${e}`) }))}
        />
      </PageHeader>
      <Alert type="info" showIcon message={t('templates.hint')} style={{ marginBottom: 16 }} />
      <DataTable<ChecklistTemplateView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('templates.empty') }}
        columns={[
          {
            title: t('templates.name'),
            key: 'name',
            render: (_, r) => (
              <Link to="/people/checklist-templates/$templateId" params={{ templateId: r.id }}>
                {r.name}
              </Link>
            ),
          },
          { title: t('templates.code'), dataIndex: 'code', render: (v?: string | null) => (v ? <code>{v}</code> : null) },
          { title: t('field.event'), dataIndex: 'eventType', render: (v: ChecklistEvent) => t(`event.${v}`) },
          { title: t('templates.legalEntity'), dataIndex: 'legalEntityId', render: (id?: UUID | null) => (id ? <LegalEntityName id={id} /> : t('templates.all')) },
          { title: t('templates.employeeCategory'), dataIndex: 'employeeCategoryCode', render: (v?: string | null) => v ?? t('templates.all') },
          { title: t('templates.taskCount'), key: 'tasks', render: (_, r) => r.tasks.length },
          { title: t('field.status'), dataIndex: 'active', render: (a: boolean) => (a ? <Tag color="green">{t('templates.active')}</Tag> : <Tag>{t('templates.inactive')}</Tag>) },
          { title: t('templates.updatedAt'), dataIndex: 'updatedAt', render: (v?: string | null) => formatDateTime(v) },
        ]}
      />
    </div>
  );
}

// -------------------------------------------------------------------------------------------------- editor

interface TaskValues {
  title: string;
  description?: string;
  ownerRole?: string;
  dueOffsetDays?: number | null;
  mandatory?: boolean;
  requiresAttachment?: boolean;
  category?: TaskCategory;
}

interface TemplateValues {
  name: string;
  nameEn?: string;
  code?: string;
  eventType: ChecklistEvent;
  legalEntityId?: UUID | null;
  employeeCategoryCode?: string | null;
  description?: string;
  active: boolean;
  tasks: TaskValues[];
}

const NEW_TASK: TaskValues = { title: '', ownerRole: 'HR', dueOffsetDays: 0, mandatory: true, requiresAttachment: false, category: 'GENERAL' };

/** Create (`templateId` = `new`) or edit a checklist template with its ordered task list. */
export function ChecklistTemplateEditorPage({ templateId }: { templateId: string }) {
  const { t } = useTranslation(CHECKLISTS_NS);
  const { t: tc } = useTranslation();
  const isNew = templateId === 'new';
  const id = isNew ? null : templateId;
  const query = useChecklistTemplate(id);
  const save = useSaveChecklistTemplate(id);
  const canEdit = usePermission(P.CHECKLIST_TEMPLATE_UPDATE);
  const fb = useFeedback();
  const navigate = useNavigate();
  const [form] = Form.useForm<TemplateValues>();
  const [listProblems, setListProblems] = useState<string[]>([]);
  const tpl = query.data;

  useEffect(() => {
    if (isNew) {
      form.setFieldsValue({ eventType: 'ONBOARDING', active: true, tasks: [{ ...NEW_TASK }] });
    } else if (tpl) {
      form.setFieldsValue({
        name: tpl.name,
        nameEn: tpl.nameEn ?? undefined,
        code: tpl.code ?? undefined,
        eventType: tpl.eventType,
        legalEntityId: tpl.legalEntityId ?? undefined,
        employeeCategoryCode: tpl.employeeCategoryCode ?? undefined,
        description: tpl.description ?? undefined,
        active: tpl.active,
        tasks: tpl.tasks.map((x) => ({ ...x, description: x.description ?? undefined })),
      });
    }
  }, [isNew, tpl, form]);

  if (!isNew && query.isLoading) return <Skeleton active />;
  if (!isNew && (query.error || !tpl)) {
    return <Result status="404" title={t('templates.notFound')} extra={query.error ? <ProblemAlert error={query.error} /> : null} />;
  }

  const submit = async () => {
    let v: TemplateValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    setListProblems([]);
    try {
      const saved = await save.mutateAsync({
        code: v.code?.trim() || null,
        eventType: v.eventType,
        legalEntityId: v.legalEntityId || null,
        employeeCategoryCode: v.employeeCategoryCode || null,
        name: v.name.trim(),
        nameEn: v.nameEn?.trim() || null,
        description: v.description?.trim() || null,
        active: v.active,
        version: tpl?.version ?? null,
        tasks: (v.tasks ?? []).map((x) => ({
          title: x.title.trim(),
          description: x.description?.trim() || null,
          ownerRole: (x.ownerRole ?? 'HR').trim().toUpperCase(),
          dueOffsetDays: x.dueOffsetDays ?? 0,
          mandatory: !!x.mandatory,
          requiresAttachment: !!x.requiresAttachment,
          category: x.category ?? 'GENERAL',
        })),
      });
      fb.saved();
      if (isNew) void navigate({ to: '/people/checklist-templates/$templateId', params: { templateId: saved.id } });
    } catch (error) {
      if (isProblem(error, 'invalid-tasks')) {
        const problems = (error.problem.problems as TaskProblem[] | undefined) ?? [];
        form.setFields(
          problems.filter((p) => p.index >= 0).map((p) => ({ name: ['tasks', p.index, p.field] as never, errors: [p.message] })),
        );
        setListProblems(problems.filter((p) => p.index < 0).map((p) => p.message));
      } else {
        applyFieldErrors(form, error);
      }
    }
  };

  const readOnly = !canEdit;
  return (
    <div>
      <PageHeader
        title={isNew ? t('templates.new') : t('templates.editTitle', { name: tpl?.name ?? '' })}
        breadcrumb={[
          { label: t('title'), to: '/people/checklists' },
          { label: t('templates.title'), to: '/people/checklist-templates' },
          { label: isNew ? t('templates.new') : (tpl?.name ?? '') },
        ]}
        extra={
          <PermissionGate anyOf={P.CHECKLIST_TEMPLATE_UPDATE}>
            <Button type="primary" loading={save.isPending} onClick={() => void submit()}>
              {tc('action.save')}
            </Button>
          </PermissionGate>
        }
      />
      {save.error && !isProblem(save.error, 'validation-failed') ? <ProblemAlert error={save.error} /> : null}
      {listProblems.length > 0 ? <Alert type="error" showIcon message={listProblems.join(' ')} style={{ marginBottom: 16 }} /> : null}
      <Form<TemplateValues> form={form} layout="vertical" disabled={readOnly}>
        <Card title={t('templates.general')} style={{ marginBottom: 16 }}>
          <Space wrap align="start">
            <Form.Item name="name" label={t('templates.name')} rules={[{ required: true, whitespace: true, message: t('errors.invalid-name') }, { max: 200 }]} style={{ minWidth: 320 }}>
              <Input />
            </Form.Item>
            <Form.Item name="nameEn" label={t('templates.nameEn')} rules={[{ max: 200 }]} style={{ minWidth: 280 }}>
              <Input />
            </Form.Item>
            <Form.Item name="code" label={t('templates.code')} rules={[{ pattern: /^[A-Za-z][A-Za-z0-9_]{1,39}$/, message: t('errors.invalid-code') }]}>
              <Input style={{ textTransform: 'uppercase' }} />
            </Form.Item>
          </Space>
          <Space wrap align="start">
            <Form.Item name="eventType" label={t('field.event')} rules={[{ required: true }]}>
              <Select style={{ width: 200 }} options={CHECKLIST_EVENTS.map((e) => ({ value: e, label: t(`event.${e}`) }))} />
            </Form.Item>
            <Form.Item name="legalEntityId" label={t('templates.legalEntity')} extra={t('templates.emptyAll')}>
              <LegalEntitySelect style={{ width: 280 }} />
            </Form.Item>
            <Form.Item name="employeeCategoryCode" label={t('templates.employeeCategory')} extra={t('templates.emptyAll')}>
              <EmployeeCategorySelect style={{ width: 240 }} />
            </Form.Item>
            <Form.Item name="active" label={t('templates.active')} valuePropName="checked">
              <Switch />
            </Form.Item>
          </Space>
          <Form.Item name="description" label={t('templates.description')} rules={[{ max: 2000 }]}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Card>

        <Card title={t('templates.tasks')}>
          <Typography.Paragraph type="secondary">{t('templates.tasksHint')}</Typography.Paragraph>
          <Form.List
            name="tasks"
            rules={[{ validator: async (_, list?: TaskValues[]) => { if (!list || list.length === 0) throw new Error(t('templates.atLeastOne')); } }]}
          >
            {(fields, { add, remove, move }, { errors }) => (
              <>
                {fields.map((f, i) => (
                  <Card key={f.key} size="small" style={{ marginBottom: 8 }} title={`${i + 1}.`}
                    extra={
                      readOnly ? null : (
                        <Space size={0}>
                          <Tooltip title={t('templates.moveUp')}>
                            <Button type="text" size="small" icon={<ArrowUpOutlined />} disabled={i === 0} onClick={() => move(i, i - 1)} aria-label={t('templates.moveUp')} />
                          </Tooltip>
                          <Tooltip title={t('templates.moveDown')}>
                            <Button type="text" size="small" icon={<ArrowDownOutlined />} disabled={i === fields.length - 1} onClick={() => move(i, i + 1)} aria-label={t('templates.moveDown')} />
                          </Tooltip>
                          <Button type="text" size="small" danger icon={<DeleteOutlined />} onClick={() => remove(f.name)} aria-label={t('templates.removeTask')} />
                        </Space>
                      )
                    }
                  >
                    <Space wrap align="start">
                      <Form.Item name={[f.name, 'title']} label={t('field.task')} rules={[{ required: true, whitespace: true, message: t('templates.titleRequired') }, { max: 200 }]} style={{ minWidth: 320 }}>
                        <Input />
                      </Form.Item>
                      <Form.Item name={[f.name, 'ownerRole']} label={t('field.owner')} rules={[{ pattern: /^[A-Za-z][A-Za-z0-9_]{1,39}$/, message: t('templates.ownerInvalid') }]}>
                        <AutoComplete style={{ width: 180 }} options={BUILTIN_OWNERS.map((o) => ({ value: o, label: t(`owner.${o}`) }))} />
                      </Form.Item>
                      <Form.Item name={[f.name, 'dueOffsetDays']} label={t('templates.dueOffset')} rules={[{ type: 'number', min: -365, max: 365 }]}>
                        <InputNumber min={-365} max={365} style={{ width: 120 }} />
                      </Form.Item>
                      <Form.Item name={[f.name, 'category']} label={t('templates.category')}>
                        <Select style={{ width: 160 }} options={TASK_CATEGORIES.map((c) => ({ value: c, label: t(`category.${c}`) }))} />
                      </Form.Item>
                    </Space>
                    <Space wrap>
                      <Form.Item name={[f.name, 'mandatory']} valuePropName="checked" noStyle>
                        <Checkbox>{t('mandatory')}</Checkbox>
                      </Form.Item>
                      <Form.Item name={[f.name, 'requiresAttachment']} valuePropName="checked" noStyle>
                        <Checkbox>{t('templates.requiresAttachment')}</Checkbox>
                      </Form.Item>
                    </Space>
                    <Form.Item name={[f.name, 'description']} label={t('templates.description')} rules={[{ max: 2000 }]} style={{ marginTop: 8, marginBottom: 0 }}>
                      <Input.TextArea rows={1} />
                    </Form.Item>
                  </Card>
                ))}
                {readOnly ? null : (
                  <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({ ...NEW_TASK })}>
                    {t('templates.addTask')}
                  </Button>
                )}
                <Form.ErrorList errors={errors} />
              </>
            )}
          </Form.List>
        </Card>
      </Form>
    </div>
  );
}
