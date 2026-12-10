import { useState } from 'react';
import { Alert, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { StatusTag } from '@/shared/components';
import { formatDate, localizedName as nameOf } from '@/shared/format';
import { useLegalEntities } from '../../common';
import { useSeparationReasons } from '../separation/queries';
import '../employment/i18n';
import '../separation/i18n';
import '../family/i18n';
import '../contracts/i18n';
import type { StatutoryReportStatus, StatutoryReportType, StatutoryReportView } from './api';
import './i18n';

/** Selected legal entity, defaulting to the first one in scope once the lookup arrives (reports need one). */
export function useLegalEntityChoice(): [UUID | undefined, (id: UUID | undefined) => void] {
  const legalEntities = useLegalEntities();
  const [chosen, setChosen] = useState<UUID | undefined>();
  return [chosen ?? legalEntities.data?.[0]?.id, setChosen];
}

const STATUS_COLOURS: Record<StatutoryReportStatus, string> = {
  DRAFT: 'default',
  GENERATED: 'gold',
  SUBMITTED: 'blue',
  ACKNOWLEDGED: 'green',
  CANCELLED: 'default',
};

export function ReportStatusTag({ status }: { status: StatutoryReportStatus }) {
  const { t } = useTranslation('people-reports');
  return (
    <Tag color={STATUS_COLOURS[status] ?? 'default'}>
      {t(`statutory.statuses.${status}`, { defaultValue: status })}
    </Tag>
  );
}

/** Generic status tag with labels from this namespace (inbox statuses). */
export function LabelledStatus({ status, prefix }: { status: string; prefix: string }) {
  const { t } = useTranslation('people-reports');
  return (
    <StatusTag status={status} labels={{ [status]: t(`${prefix}.${status}`, { defaultValue: status }) }} />
  );
}

export function reportTypeLabel(t: (k: string) => string, type: StatutoryReportType) {
  return t(`statutory.types.${type}`);
}

export function periodLabel(r: Pick<StatutoryReportView, 'periodStart' | 'periodEnd'>) {
  return `${formatDate(r.periodStart)} – ${formatDate(r.periodEnd)}`;
}

/** Breakdown map (`{ code: count }`) as tags, each code through `label` (the code itself when none). */
export function CountMap({ value, label }: { value: Record<string, number> | null | undefined; label?: (code: string) => string }) {
  const entries = Object.entries(value ?? {});
  if (entries.length === 0) return <Typography.Text type="secondary">—</Typography.Text>;
  return (
    <Space size={[4, 4]} wrap>
      {entries.map(([k, n]) => (
        <Tag key={k} title={k}>
          {label ? label(k) : k}: {n}
        </Tag>
      ))}
    </Space>
  );
}

/**
 * Labels of the codes the People reports carry (hire / separation types, legal grounds, contract types, dependant
 * changes), taken from the areas that own them so a report reads like the record pages.
 */
export function useReportCodeLabels() {
  const { t, i18n } = useTranslation('people-reports');
  const { t: te } = useTranslation('people-employment');
  const { t: ts } = useTranslation('people-separation');
  const { t: tf } = useTranslation('people-family');
  const { t: tk } = useTranslation('people-contracts');
  const reasons = useSeparationReasons();
  const unspecified = (c: string) => (c === 'UNSPECIFIED' ? t('codes.unspecified') : c);
  return {
    hireType: (c: string) => te(`employment.hireTypes.${c}`, { defaultValue: unspecified(c) }),
    separationType: (c: string) => ts(`type.${c}`, { defaultValue: unspecified(c) }),
    contractType: (c: string) => tk(`type.${c}`, { defaultValue: unspecified(c) }),
    movementType: (c: string) => t(`codes.movement.${c}`, { defaultValue: c }),
    /** A movement's reason: the hire type of a hire, the separation type of a termination. */
    movementReason: (movement: string, c: string) =>
      movement === 'HIRE' ? te(`employment.hireTypes.${c}`, { defaultValue: c }) : ts(`type.${c}`, { defaultValue: c }),
    legalGround: (c: string) => {
      const g = reasons.data?.grounds.find((x) => x.code === c);
      return (g && nameOf(g, i18n.language)) || c;
    },
    changeType: (c: string) => t(`codes.change.${c}`, { defaultValue: c }),
    dependantReason: (c: string) => tf(`dependants.reasons.${c}`, { defaultValue: c }),
    dependantStatus: (c: string) => tf(`dependants.status.${c}`, { defaultValue: c }),
  };
}

/** Notice whether identifiers on screen are masked (default) or revealed for a sensitive-data holder. */
export function IdentityNotice({ revealed }: { revealed: boolean }) {
  const { t } = useTranslation('people-reports');
  return (
    <Alert
      type={revealed ? 'warning' : 'info'}
      showIcon
      message={revealed ? t('common.revealed') : t('common.masked')}
      style={{ marginBottom: 12 }}
    />
  );
}
