import { Form, Input, InputNumber, Select } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, useFeedback } from '@/shared/components';
import { pipelineApi, STAGE_TYPES, type StageInput } from './api';
import { useRecMutation } from './queries';
import { codeOptions, NS, useCodeLabel } from './components';

/** NEW / HIRED / REJECTED / WITHDRAWN come from the template and cannot be added per opening. */
const ADDABLE = STAGE_TYPES.filter((s) => !['NEW', 'HIRED', 'REJECTED', 'WITHDRAWN'].includes(s));

/** A stage for this opening only (BR-REC-027); the template is untouched. */
export function AddOpeningStageDrawer({ openingId, open, onClose }: { openingId: UUID; open: boolean; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const feedback = useFeedback();
  const [form] = Form.useForm();
  const add = useRecMutation((v: StageInput) => pipelineApi.addOpeningStage(openingId, v));
  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={t('board.addStage')}
      submitting={add.isPending}
      error={add.error}
      onSubmit={() =>
        void form
          .validateFields()
          .then((v) => add.mutateAsync({ ...v, seq: v.seq ?? null }))
          .then(() => {
            feedback.created();
            form.resetFields();
            onClose();
          })
          .catch(() => undefined)
      }
    >
      <Form form={form} layout="vertical" initialValues={{ stageType: 'INTERVIEW' }}>
        <Form.Item name="code" label={t('field.code')} rules={[{ required: true, max: 40 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="nameVi" label={t('field.nameVi')} rules={[{ required: true, max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="nameEn" label={t('field.nameEn')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="stageType" label={t('field.stageType')} rules={[{ required: true }]}>
          <Select options={codeOptions(ADDABLE, (c) => label('stageType', c))} />
        </Form.Item>
        <Form.Item name="seq" label={t('field.seq')} extra={t('board.seqHint')}>
          <InputNumber min={1} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
