import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Form, Input, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { applyFieldErrors } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { LEGAL_BASIS_MAX, type DecisionLegalBasisEntry, type DecisionType, type DecisionView } from './api';
import { useDecisionActions, useDecisionLegalBases, useDecisionLegalBasisActions } from './queries';
import { CONTRACTS_NS as NS } from './i18n';

/**
 * Legal basis (căn cứ pháp lý) of HR decisions (BR-PPL-130; review 2026-12-07 Q11): a catalogue text per decision type
 * that HR can edit, copied onto each decision and editable on the decision until it is signed.
 */

/** The legal basis lines as printed (one per line). */
export function LegalBasisText({ text }: { text?: string | null }) {
  if (!text) return <>—</>;
  return <div style={{ whiteSpace: 'pre-line' }}>{text}</div>;
}

/**
 * `legalBasis` item of a decision form. When `typeField` is given (issue), the text follows the catalogue of the
 * chosen type until the user edits it.
 */
export function LegalBasisFormItem({ typeField }: { typeField?: string }) {
  const { t } = useTranslation(NS);
  const form = Form.useFormInstance();
  const type = Form.useWatch(typeField ?? '__none__', form) as DecisionType | undefined;
  const catalogue = useDecisionLegalBases(!!typeField);
  const lastPrefill = useRef<string | undefined>(undefined);

  useEffect(() => {
    if (!typeField || !type || !catalogue.data) return;
    const text = catalogue.data.find((e) => e.decisionTypeCode === type)?.legalBasis ?? '';
    const current = form.getFieldValue('legalBasis') as string | undefined;
    // replace only an untouched or prefilled text, never what the user typed
    if (!current || current === lastPrefill.current) {
      form.setFieldValue('legalBasis', text);
      lastPrefill.current = text;
    }
  }, [typeField, type, catalogue.data, form]);

  return (
    <Form.Item name="legalBasis" label={t('legalBasis.label')} extra={t('legalBasis.hint')} rules={[{ max: LEGAL_BASIS_MAX }]}>
      <Input.TextArea autoSize={{ minRows: 3, maxRows: 10 }} />
    </Form.Item>
  );
}

/** Edits the legal basis of one decision (until SIGNED). */
export function LegalBasisDrawer({ open, decision, onClose }: { open: boolean; decision: DecisionView; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm();
  const { legalBasis } = useDecisionActions(decision.id);

  useEffect(() => {
    if (open) form.setFieldsValue({ legalBasis: decision.legalBasis ?? '' });
  }, [open, decision.legalBasis, form]);

  const onSubmit = async () => {
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await legalBasis.mutateAsync({ legalBasis: (v.legalBasis as string | undefined)?.trim() || null, version: decision.version });
      fb.done(t('legalBasis.saved'));
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={t('legalBasis.editTitle', { no: decision.decisionNo ?? '' })}
      onSubmit={() => void onSubmit()}
      submitting={legalBasis.isPending}
      error={legalBasis.error}
      width={560}
    >
      <Form form={form} layout="vertical">
        <LegalBasisFormItem />
      </Form>
    </FormDrawer>
  );
}

/** Catalogue page: one text per decision type; a type without tenant text uses the generic default [verify-legal]. */
export function DecisionLegalBasesPage() {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const q = useDecisionLegalBases();
  const { save, reset } = useDecisionLegalBasisActions();
  const [editing, setEditing] = useState<DecisionLegalBasisEntry | null>(null);
  const [form] = Form.useForm();

  useEffect(() => {
    if (editing) form.setFieldsValue({ legalBasis: editing.legalBasis ?? '' });
  }, [editing, form]);

  const onSubmit = async () => {
    if (!editing) return;
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({ type: editing.decisionTypeCode, legalBasis: (v.legalBasis as string).trim(), version: editing.version });
      fb.done(t('legalBasis.saved'));
      setEditing(null);
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };
  const onReset = async (type: DecisionType) => {
    try {
      await reset.mutateAsync(type);
      fb.done(t('legalBasis.resetDone'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('legalBasis.catalogueTitle')} subTitle={t('legalBasis.catalogueSubtitle')} />
      <Alert type="warning" showIcon message={t('legalBasis.verifyLegalNotice')} style={{ marginBottom: 12 }} />
      <Card size="small">
        <DataTable<DecisionLegalBasisEntry>
          rowKey="decisionTypeCode"
          data={q.data}
          isLoading={q.isLoading}
          error={q.error}
          columns={[
            {
              title: t('field.decisionType'),
              dataIndex: 'decisionTypeCode',
              width: 260,
              render: (c: string, e) => (
                <Space direction="vertical" size={4}>
                  <Typography.Text>{t(`decisionType.${c}`, { defaultValue: c })}</Typography.Text>
                  {e.builtIn ? <Tag color="orange">{t('legalBasis.builtIn')}</Tag> : <Tag color="blue">{t('legalBasis.tenant')}</Tag>}
                </Space>
              ),
            },
            { title: t('legalBasis.label'), dataIndex: 'legalBasis', render: (v: string | null) => <LegalBasisText text={v} /> },
            {
              title: '',
              key: 'actions',
              width: 180,
              render: (_, e) => (
                <PermissionGate anyOf={P.DECISION_UPDATE}>
                  <Space>
                    <Button size="small" onClick={() => setEditing(e)}>
                      {tc('action.edit')}
                    </Button>
                    {!e.builtIn ? (
                      <ConfirmButton size="small" title={t('legalBasis.confirmReset')} onConfirm={() => onReset(e.decisionTypeCode)}>
                        {t('legalBasis.reset')}
                      </ConfirmButton>
                    ) : null}
                  </Space>
                </PermissionGate>
              ),
            },
          ]}
        />
      </Card>
      <FormDrawer
        open={!!editing}
        onClose={() => setEditing(null)}
        title={editing ? t('legalBasis.editTypeTitle', { type: t(`decisionType.${editing.decisionTypeCode}`) }) : ''}
        onSubmit={() => void onSubmit()}
        submitting={save.isPending}
        error={save.error}
        width={560}
      >
        <Form form={form} layout="vertical">
          <Form.Item
            name="legalBasis"
            label={t('legalBasis.label')}
            extra={t('legalBasis.hint')}
            rules={[{ required: true, whitespace: true, message: t('legalBasis.required') }, { max: LEGAL_BASIS_MAX }]}
          >
            <Input.TextArea autoSize={{ minRows: 5, maxRows: 14 }} />
          </Form.Item>
        </Form>
      </FormDrawer>
    </div>
  );
}
