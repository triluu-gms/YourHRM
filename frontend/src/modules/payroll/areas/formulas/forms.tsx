import { useState } from 'react';
import { Checkbox, Form, Input, Modal, Select, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { FormDrawer, ProblemAlert, useFeedback } from '@/shared/components';
import { clean, PAY_NS } from '../../common';
import { CODE_PATTERN, RESULT_TYPES, type Formula, type ResultType } from './api';
import { useCreateFormula, useUpdateFormula } from './queries';
import { FORMULAS_NS } from './i18n';

/** Validator for upper-case codes (input is upper-cased on save). */
export function codeRule(message: string) {
  return {
    validator: (_: unknown, value?: string) =>
      !value || CODE_PATTERN.test(value.trim().toUpperCase()) ? Promise.resolve() : Promise.reject(new Error(message)),
  };
}

interface FormulaValues {
  code?: string;
  name: string;
  resultType: ResultType;
  status: 'ACTIVE' | 'INACTIVE';
}

export function FormulaDrawer({
  formula,
  onClose,
  onSaved,
}: {
  formula?: Formula;
  onClose: () => void;
  onSaved?: (f: Formula) => void;
}) {
  const { t } = useTranslation();
  const { t: tf } = useTranslation(FORMULAS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<FormulaValues>();
  const create = useCreateFormula();
  const update = useUpdateFormula(formula?.id ?? '');
  const editing = !!formula;
  const mutation = editing ? update : create;

  const submit = async () => {
    let v: FormulaValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const body = {
        code: editing ? formula.code : (clean(v.code)?.toUpperCase() ?? null),
        name: v.name.trim(),
        resultType: v.resultType,
        status: editing ? v.status : null,
        version: formula?.version ?? null,
      };
      const saved = editing ? await update.mutateAsync(body) : await create.mutateAsync(body);
      if (editing) fb.saved();
      else fb.created();
      onSaved?.(saved);
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={editing ? tf('formula.editTitle', { code: formula.code }) : tf('formula.create')}
      onSubmit={() => void submit()}
      submitting={mutation.isPending}
      error={mutation.error}
    >
      <Form<FormulaValues>
        form={form}
        layout="vertical"
        initialValues={
          formula
            ? { code: formula.code, name: formula.name, resultType: formula.resultType, status: formula.status }
            : { resultType: 'DECIMAL', status: 'ACTIVE' }
        }
      >
        <Form.Item
          name="code"
          label={t('field.code')}
          rules={editing ? [] : [{ required: true, whitespace: true, message: tp('common.codeRequired') }, codeRule(tp('common.codeInvalid'))]}
        >
          <Input autoComplete="off" disabled={editing} style={{ fontFamily: 'monospace' }} />
        </Form.Item>
        <Form.Item name="name" label={t('field.name')} rules={[{ required: true, whitespace: true, message: tp('common.nameRequired') }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="resultType" label={tf('field.resultType')} extra={tf('formula.resultTypeHint')}>
          <Select options={RESULT_TYPES.map((r) => ({ value: r, label: tf(`resultType.${r}`) }))} />
        </Form.Item>
        {editing ? (
          <Form.Item name="status" label={t('field.status')}>
            <Select options={(['ACTIVE', 'INACTIVE'] as const).map((s) => ({ value: s, label: t(`status.${s}`) }))} />
          </Form.Item>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

/** Publishes a DRAFT (formula or lookup table version); `closeOpenEnded` ends the open-ended published version. */
export function PublishModal({
  title,
  onClose,
  onPublish,
  submitting,
  error,
}: {
  title: string;
  onClose: () => void;
  onPublish: (closeOpenEnded: boolean) => Promise<unknown>;
  submitting: boolean;
  error: unknown;
}) {
  const { t } = useTranslation();
  const { t: tf } = useTranslation(FORMULAS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const [closeOpenEnded, setCloseOpenEnded] = useState(true);
  return (
    <Modal
      open
      title={title}
      onCancel={onClose}
      onOk={() => void onPublish(closeOpenEnded).then(onClose, () => undefined)}
      okText={tf('version.publish')}
      cancelText={t('action.cancel')}
      confirmLoading={submitting}
    >
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      <Typography.Paragraph>{tf('version.publishHint')}</Typography.Paragraph>
      <Checkbox checked={closeOpenEnded} onChange={(e) => setCloseOpenEnded(e.target.checked)}>
        {tp('common.closeOpenEnded')}
      </Checkbox>
    </Modal>
  );
}
