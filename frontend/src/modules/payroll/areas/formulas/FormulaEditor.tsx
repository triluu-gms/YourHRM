import { useMemo, useRef, useState } from 'react';
import { Alert, Button, Col, Collapse, DatePicker, Drawer, Empty, Form, Input, List, Row, Space, Tag, Typography } from 'antd';
import type { TextAreaRef } from 'antd/es/input/TextArea';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, today } from '@/shared/format';
import { fromExclusiveEnd, iso, PAY_NS, toExclusiveEnd } from '../../common';
import type { Diagnostic, Formula, FormulaCatalogue, FormulaVersion, Validation } from './api';
import { useFormulaCatalogue, useSaveFormulaVersion, useValidateFormula } from './queries';
import { FORMULAS_NS } from './i18n';
// Dev1 pay-p2 (BR-PAY-006): syntax highlighting and trial of the text being written
import { PermissionGate } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { YflCode } from './ide/YflCode';
import { FormulaTrialDrawer } from './ide/FormulaTrialDrawer';
import { FORMULA_IDE_NS } from './ide/i18n';

interface Values {
  validFrom: Dayjs;
  lastDay?: Dayjs | null;
  expression: string;
}

/** Diagnostics as "line:column – message" in the UI language. */
export function DiagnosticList({ items }: { items: Diagnostic[] }) {
  const { i18n } = useTranslation();
  if (items.length === 0) return null;
  const en = i18n.language.startsWith('en');
  return (
    <List
      size="small"
      bordered
      dataSource={items}
      renderItem={(d) => (
        <List.Item>
          <Space align="start">
            <Tag color="red">
              {d.line}:{d.column}
            </Tag>
            <span>{en ? d.messageEn : d.messageVi}</span>
            <Typography.Text type="secondary" code>
              {d.code}
            </Typography.Text>
          </Space>
        </List.Item>
      )}
    />
  );
}

/**
 * Writes a formula version (new DRAFT or a change to a DRAFT): the YFL text, its validity, a check against the
 * catalogue in force on the start date (US-PAY-007), and the catalogue itself: a click inserts a name at the cursor.
 */
export function FormulaEditor({
  formula,
  version,
  onClose,
}: {
  formula: Formula;
  version?: FormulaVersion;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { t: tf } = useTranslation(FORMULAS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<Values>();
  const save = useSaveFormulaVersion(formula.id);
  const validate = useValidateFormula();
  const [result, setResult] = useState<Validation | null>(null);
  const textRef = useRef<TextAreaRef>(null);
  const validFrom = Form.useWatch('validFrom', form);
  const expression = (Form.useWatch('expression', form) as string | undefined) ?? '';
  const { t: ti } = useTranslation(FORMULA_IDE_NS);
  const [trying, setTrying] = useState(false);
  const asOf = iso(validFrom) ?? today();

  const check = async () => {
    const expression = (form.getFieldValue('expression') as string | undefined) ?? '';
    if (!expression.trim()) return;
    try {
      setResult(await validate.mutateAsync({ expression, resultType: formula.resultType, asOf }));
    } catch {
      setResult(null);
    }
  };

  const insert = (text: string) => {
    const el = textRef.current?.resizableTextArea?.textArea;
    const current = (form.getFieldValue('expression') as string | undefined) ?? '';
    const start = el?.selectionStart ?? current.length;
    const end = el?.selectionEnd ?? current.length;
    const next = current.slice(0, start) + text + current.slice(end);
    form.setFieldValue('expression', next);
    setResult(null);
    requestAnimationFrame(() => {
      el?.focus();
      el?.setSelectionRange(start + text.length, start + text.length);
    });
  };

  const submit = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const saved = await save.mutateAsync({
        versionId: version?.id,
        body: {
          validFrom: iso(v.validFrom) as string,
          validTo: toExclusiveEnd(v.lastDay),
          expression: v.expression,
          version: version?.version ?? null,
        },
      });
      if (saved.diagnostics.length > 0) {
        setResult({ ok: false, type: null, dependencies: saved.dependencies, errors: saved.diagnostics });
        fb.done(tf('editor.savedWithErrors'));
        return;
      }
      if (version) fb.saved();
      else fb.created();
      onClose();
    } catch {
      // shown in the drawer
    }
  };

  return (
    <Drawer
      open
      onClose={onClose}
      width={1100}
      title={version ? tf('editor.editTitle', { code: formula.code, no: version.versionNo }) : tf('editor.createTitle', { code: formula.code })}
      extra={
        <Space>
          <Button onClick={onClose}>{t('action.cancel')}</Button>
          <Button onClick={() => void check()} loading={validate.isPending}>
            {tf('editor.check')}
          </Button>
          <PermissionGate anyOf={P.FORMULA_TRIAL}>
            <Button onClick={() => setTrying(true)} disabled={!expression.trim()}>
              {ti('trial.open')}
            </Button>
          </PermissionGate>
          <Button type="primary" onClick={() => void submit()} loading={save.isPending}>
            {t('action.save')}
          </Button>
        </Space>
      }
    >
      {save.error ? <ProblemAlert error={save.error} style={{ marginBottom: 12 }} /> : null}
      <Row gutter={24}>
        <Col xs={24} lg={15}>
          <Form<Values>
            form={form}
            layout="vertical"
            initialValues={
              version
                ? { validFrom: dayjs(version.validFrom), lastDay: fromExclusiveEnd(version.validTo), expression: version.expression }
                : { validFrom: dayjs().startOf('month'), expression: '' }
            }
            onValuesChange={(changed: Partial<Values>) => {
              if ('expression' in changed) setResult(null);
            }}
          >
            <Row gutter={16}>
              <Col xs={24} md={12}>
                <Form.Item name="validFrom" label={t('field.validFrom')} rules={[{ required: true, message: tp('common.validFromRequired') }]}>
                  <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
                </Form.Item>
              </Col>
              <Col xs={24} md={12}>
                <Form.Item name="lastDay" label={tp('common.lastDay')} extra={tp('common.lastDayHint')}>
                  <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
                </Form.Item>
              </Col>
            </Row>
            <Form.Item
              name="expression"
              label={tf('editor.expression', { type: tf(`resultType.${formula.resultType}`) })}
              rules={[{ required: true, whitespace: true, message: tf('editor.expressionRequired') }]}
            >
              <Input.TextArea
                ref={textRef}
                rows={14}
                spellCheck={false}
                style={{ fontFamily: 'monospace', fontSize: 13 }}
                placeholder={'ROUND(ELEMENT("BASE_SALARY") * ATT("WORKED_DAYS") / ATT("STD_DAYS"), 0)'}
              />
            </Form.Item>
          </Form>
          {expression.trim() ? (
            <div style={{ marginBottom: 12 }}>
              <Typography.Text type="secondary">{ti('highlight.preview')}</Typography.Text>
              <YflCode text={expression} />
            </div>
          ) : null}
          {validate.error ? <ProblemAlert error={validate.error} /> : null}
          {result ? (
            result.ok ? (
              <Alert
                type="success"
                showIcon
                message={tf('editor.ok', { type: result.type ?? '' })}
                description={
                  result.dependencies.length > 0 ? (
                    <span>
                      {tf('editor.dependencies')}:{' '}
                      {result.dependencies.map((d) => (
                        <Tag key={d}>{d}</Tag>
                      ))}
                    </span>
                  ) : undefined
                }
              />
            ) : (
              <>
                <Alert type="error" showIcon style={{ marginBottom: 8 }} message={tf('editor.errors', { count: result.errors.length })} />
                <DiagnosticList items={result.errors} />
              </>
            )
          ) : null}
        </Col>
        <Col xs={24} lg={9}>
          <CataloguePanel asOf={asOf} onPick={insert} />
        </Col>
      </Row>
      {trying ? <FormulaTrialDrawer formula={formula} versions={[]} text={expression} onClose={() => setTrying(false)} /> : null}
    </Drawer>
  );
}

// ------------------------------------------------------------------------------------------------ catalogue

function CataloguePanel({ asOf, onPick }: { asOf: string; onPick: (text: string) => void }) {
  const { t: tf } = useTranslation(FORMULAS_NS);
  const { i18n } = useTranslation();
  const en = i18n.language.startsWith('en');
  const q = useFormulaCatalogue(asOf);
  const [filter, setFilter] = useState('');
  const c = q.data;
  const f = filter.trim().toLowerCase();
  const match = (...s: (string | null | undefined)[]) => !f || s.some((x) => x?.toLowerCase().includes(f));

  const sections = useMemo(() => (c ? buildSections(c, en, match) : []), [c, en, f]); // eslint-disable-line react-hooks/exhaustive-deps

  return (
    <div>
      <Typography.Title level={5} style={{ marginTop: 0 }}>
        {tf('catalogue.title')}
      </Typography.Title>
      <Typography.Paragraph type="secondary">{tf('catalogue.hint', { version: c?.languageVersion ?? '' })}</Typography.Paragraph>
      <Input.Search allowClear placeholder={tf('catalogue.search')} onChange={(e) => setFilter(e.target.value)} style={{ marginBottom: 8 }} />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {c && sections.every((s) => s.items.length === 0) ? <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} /> : null}
      <Collapse
        size="small"
        defaultActiveKey={['functions']}
        items={sections
          .filter((s) => s.items.length > 0)
          .map((s) => ({
            key: s.key,
            label: `${tf(`catalogue.${s.key}`)} (${s.items.length})`,
            children: (
              <div style={{ maxHeight: 280, overflow: 'auto' }}>
                {s.items.map((it) => (
                  <div key={it.insert + it.label} style={{ marginBottom: 6 }}>
                    <Button size="small" type="link" style={{ padding: 0, fontFamily: 'monospace' }} onClick={() => onPick(it.insert)}>
                      {it.label}
                    </Button>
                    {it.help ? (
                      <Typography.Text type="secondary" style={{ display: 'block', fontSize: 12 }}>
                        {it.help}
                      </Typography.Text>
                    ) : null}
                  </div>
                ))}
              </div>
            ),
          }))}
      />
    </div>
  );
}

interface Item {
  label: string;
  insert: string;
  help?: string | null;
}

function buildSections(c: FormulaCatalogue, en: boolean, match: (...s: (string | null | undefined)[]) => boolean) {
  const sections: { key: string; items: Item[] }[] = [
    {
      key: 'functions',
      items: c.functions
        .filter((x) => match(x.name, x.descriptionVi, x.descriptionEn))
        .map((x) => ({ label: x.signature, insert: `${x.name}(`, help: en ? x.descriptionEn : x.descriptionVi })),
    },
    {
      key: 'components',
      items: c.components
        .filter((x) => match(x.code, x.nameVi, x.nameEn))
        .map((x) => ({ label: x.code, insert: c.bareCodes ? x.code : `ELEMENT("${x.code}")`, help: en ? (x.nameEn ?? x.nameVi) : x.nameVi })),
    },
    {
      key: 'params',
      items: c.params.filter((x) => match(x.key)).map((x) => ({ label: x.key, insert: `PARAM("${x.key}")`, help: x.type })),
    },
    { key: 'attendance', items: c.attendance.filter((x) => match(x)).map((x) => ({ label: x, insert: `ATT("${x}")` })) },
    {
      key: 'employeeAttributes',
      items: c.employeeAttributes
        .filter((x) => match(x.code, x.labelVi, x.labelEn))
        .map((x) => ({ label: x.code, insert: `EMP("${x.code}")`, help: `${en ? x.labelEn : x.labelVi} · ${x.type}` })),
    },
    { key: 'ytd', items: c.ytd.filter((x) => match(x)).map((x) => ({ label: x, insert: `YTD("${x}")` })) },
    {
      key: 'tables',
      items: c.tables
        .filter((x) => match(x.code, x.name))
        .map((x) => ({ label: `${x.function}("${x.code}", …)`, insert: `${x.function}("${x.code}", `, help: x.name })),
    },
  ];
  return sections;
}
