import { useState } from 'react';
import { InputNumber, Select, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { LegalEntitySelect } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { CLOSE_LEVELS, type CloseCatalogueEntry, type CloseRule } from './api';
import { useCloseCatalogue, useCloseRules, useSaveCloseRule } from './queries';
import { RUN_CONTROL_NS } from './i18n';

const LEVEL_COLOURS: Record<string, string> = { OFF: 'default', WARN: 'gold', BLOCK: 'red' };

/** BR-PAY-080: the level (off / warn / block) and tolerance of each payroll close rule, tenant-wide or per legal entity. */
export function CloseRulesPage() {
  const { t } = useTranslation(RUN_CONTROL_NS);
  const fb = useFeedback();
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const catalogue = useCloseCatalogue();
  const rules = useCloseRules();
  const save = useSaveCloseRule();
  const canUpdate = usePermission(P.CLOSE_RULE_UPDATE);
  const own = (code: string): CloseRule | undefined =>
    (rules.data ?? []).find((r) => r.code === code && (r.legalEntityId ?? undefined) === legalEntityId);

  const change = (code: string, level: string, maxCount: number) => {
    const current = own(code);
    void save
      .mutateAsync({ legalEntityId: legalEntityId ?? null, ruleCode: code, level, maxCount, version: current?.version })
      .then(() => fb.saved(t('close.saved')), fb.failed);
  };

  return (
    <div>
      <PageHeader title={t('close.rulesTitle')} subTitle={t('close.rulesSubTitle')}>
        <LegalEntitySelect
          aria-label={t('close.legalEntity')}
          placeholder={t('close.tenantWide')}
          allowClear
          style={{ width: 280 }}
          value={legalEntityId}
          onChange={setLegalEntityId}
        />
      </PageHeader>
      {save.error ? <ProblemAlert error={save.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<CloseCatalogueEntry>
        rowKey="code"
        data={catalogue.data ?? []}
        isLoading={catalogue.isLoading || rules.isLoading}
        error={catalogue.error ?? rules.error}
        columns={[
          { title: t('close.title'), dataIndex: 'code', render: (c: string) => t(`close.rule.${c}`, { defaultValue: c }) },
          {
            title: t('close.suggested'),
            dataIndex: 'suggestedLevel',
            render: (l: string) => <Tag color={LEVEL_COLOURS[l]}>{t(`close.levelName.${l}`)}</Tag>,
          },
          {
            title: t('close.level'),
            key: 'level',
            render: (_, e) => {
              const r = own(e.code);
              return (
                <Select
                  aria-label={`${t('close.level')} ${e.code}`}
                  style={{ width: 140 }}
                  disabled={!canUpdate}
                  value={r?.level ?? 'OFF'}
                  onChange={(level) => change(e.code, level, r?.maxCount ?? 0)}
                  options={CLOSE_LEVELS.map((l) => ({ value: l, label: t(`close.levelName.${l}`) }))}
                />
              );
            },
          },
          {
            title: t('close.maxCount'),
            key: 'max',
            render: (_, e) => {
              const r = own(e.code);
              return (
                <InputNumber
                  aria-label={`${t('close.maxCount')} ${e.code}`}
                  min={0}
                  disabled={!canUpdate || !r}
                  value={r?.maxCount ?? 0}
                  onBlur={(ev) => {
                    const n = Number(ev.target.value);
                    if (r && Number.isFinite(n) && n !== r.maxCount) change(e.code, r.level, n);
                  }}
                />
              );
            },
          },
        ]}
      />
    </div>
  );
}
