import { useEffect } from 'react';
import { AutoComplete, Alert, Checkbox, DatePicker, Form, Input, Select, Space } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { applyFieldErrors, EmployeeSelect, toIsoDate } from '../../common';
import { BUILTIN_OWNERS, CHECKLIST_EVENTS, TASK_CATEGORIES, type ChecklistEvent, type ChecklistView, type TaskCategory } from './api';
import { CHECKLISTS_NS } from './i18n';
import { useAddChecklistTask, useChecklistTemplates, useOpenChecklist } from './queries';

interface StartValues {
  employmentId: UUID;
  eventType: ChecklistEvent;
  templateId?: UUID | null;
  anchorDate?: Dayjs | null;
}

/**
 * HR opens a checklist by hand (BR-PPL-060), e.g. when the template was added after the hire. No template = the most
 * specific active one; the anchor date defaults to the hire date (onboarding), the last working day (offboarding,
 * needs an approved separation) or today.
 */
export function StartChecklistDrawer({
  open,
  onClose,
  employmentId,
  onStarted,
}: {
  open: boolean;
  onClose: () => void;
  /** Fixed employee (from a profile); otherwise HR picks one. */
  employmentId?: UUID;
  onStarted?: (c: ChecklistView) => void;
}) {
  const { t } = useTranslation(CHECKLISTS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<StartValues>();
  const start = useOpenChecklist();
  const eventType = Form.useWatch('eventType', form);
  const templates = useChecklistTemplates(eventType, open && !!eventType);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    start.reset();
    form.setFieldsValue({ eventType: 'ONBOARDING', employmentId });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset on open only
  }, [open, form]);

  const submit = async () => {
    let v: StartValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const c = await start.mutateAsync({
        employmentId: v.employmentId,
        body: { eventType: v.eventType, templateId: v.templateId || null, anchorDate: toIsoDate(v.anchorDate) },
      });
      fb.done(t('start.done'));
      onStarted?.(c);
      onClose();
    } catch (error) {
      applyFieldErrors(form, error);
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={t('start.title')} width={480} onSubmit={() => void submit()} submitting={start.isPending} error={start.error}>
      <Form<StartValues> form={form} layout="vertical">
        {employmentId ? null : (
          <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true, message: t('start.employeeRequired') }]}>
            <EmployeeSelect />
          </Form.Item>
        )}
        <Form.Item name="eventType" label={t('field.event')} rules={[{ required: true }]}>
          <Select
            options={CHECKLIST_EVENTS.map((e) => ({ value: e, label: t(`event.${e}`) }))}
            onChange={() => form.setFieldsValue({ templateId: undefined })}
          />
        </Form.Item>
        {eventType === 'OFFBOARDING' ? <Alert type="info" showIcon message={t('start.offboardingHint')} style={{ marginBottom: 16 }} /> : null}
        <Form.Item name="templateId" label={t('start.template')} extra={t('start.templateHint')}>
          <Select
            allowClear
            loading={templates.isLoading}
            options={(templates.data ?? []).filter((x) => x.active).map((x) => ({ value: x.id, label: x.code ? `${x.code} – ${x.name}` : x.name }))}
          />
        </Form.Item>
        <Form.Item name="anchorDate" label={t('field.anchorDate')} extra={t('start.anchorHint')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

interface TaskValues {
  title: string;
  description?: string;
  ownerRole?: string;
  dueDate?: Dayjs | null;
  mandatory?: boolean;
  requiresAttachment?: boolean;
  category?: TaskCategory;
}

/** An ad-hoc task on a live checklist (not saved to the template). */
export function AddTaskDrawer({ checklistId, open, onClose }: { checklistId: UUID; open: boolean; onClose: () => void }) {
  const { t } = useTranslation(CHECKLISTS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<TaskValues>();
  const add = useAddChecklistTask(checklistId);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    add.reset();
    form.setFieldsValue({ ownerRole: 'HR', mandatory: true, requiresAttachment: false, category: 'GENERAL' });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset on open only
  }, [open, form]);

  const submit = async () => {
    let v: TaskValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await add.mutateAsync({
        title: v.title.trim(),
        description: v.description?.trim() || null,
        ownerRole: v.ownerRole?.trim().toUpperCase() || null,
        dueDate: toIsoDate(v.dueDate),
        mandatory: !!v.mandatory,
        requiresAttachment: !!v.requiresAttachment,
        category: v.category ?? 'GENERAL',
      });
      fb.done(t('addTask.done'));
      onClose();
    } catch (error) {
      applyFieldErrors(form, error);
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={t('addTask.title')} width={480} onSubmit={() => void submit()} submitting={add.isPending} error={add.error}>
      <Form<TaskValues> form={form} layout="vertical">
        <Form.Item name="title" label={t('field.task')} rules={[{ required: true, whitespace: true, message: t('templates.titleRequired') }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Space wrap align="start">
          <Form.Item name="ownerRole" label={t('field.owner')} rules={[{ pattern: /^[A-Za-z][A-Za-z0-9_]{1,39}$/, message: t('templates.ownerInvalid') }]}>
            <AutoComplete style={{ width: 180 }} options={BUILTIN_OWNERS.map((o) => ({ value: o, label: t(`owner.${o}`) }))} />
          </Form.Item>
          <Form.Item name="dueDate" label={t('field.due')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="category" label={t('templates.category')}>
            <Select style={{ width: 160 }} options={TASK_CATEGORIES.map((c) => ({ value: c, label: t(`category.${c}`) }))} />
          </Form.Item>
        </Space>
        <Space wrap style={{ marginBottom: 16 }}>
          <Form.Item name="mandatory" valuePropName="checked" noStyle>
            <Checkbox>{t('mandatory')}</Checkbox>
          </Form.Item>
          <Form.Item name="requiresAttachment" valuePropName="checked" noStyle>
            <Checkbox>{t('templates.requiresAttachment')}</Checkbox>
          </Form.Item>
        </Space>
        <Form.Item name="description" label={t('templates.description')} rules={[{ max: 2000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
