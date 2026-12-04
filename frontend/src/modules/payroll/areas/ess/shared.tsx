import { useState } from 'react';
import { Alert, Select } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { useOwnEmployments, type OwnEmployment } from '../../common';
import { PAY_ESS_NS } from './i18n';

export interface EssEmployment {
  employments: OwnEmployment[];
  employmentId?: UUID;
  setEmploymentId: (id: UUID) => void;
  ready: boolean;
}

/** The caller's employment shown on the page: the active one (else the first) until another is picked. */
export function useEssEmployment(): EssEmployment {
  const own = useOwnEmployments();
  const [picked, setPicked] = useState<UUID | undefined>();
  const list = own.employments;
  const fallback = (list.find((e) => e.status === 'ACTIVE') ?? list[0])?.employmentId;
  const employmentId = list.some((e) => e.employmentId === picked) ? picked : fallback;
  return { employments: list, employmentId, setEmploymentId: setPicked, ready: own.ready };
}

/** Switcher between concurrent employments (only when there are several) and the "no employment" notice. */
export function EmploymentBar({ choice }: { choice: EssEmployment }) {
  const { t } = useTranslation(PAY_ESS_NS);
  if (choice.ready && choice.employments.length === 0) return <Alert type="warning" showIcon message={t('noEmployment')} />;
  if (choice.employments.length < 2) return null;
  return (
    <Select<UUID>
      aria-label={t('employment')}
      style={{ minWidth: 260 }}
      value={choice.employmentId}
      onChange={choice.setEmploymentId}
      options={choice.employments.map((e) => ({ value: e.employmentId, label: `${e.employeeNo ?? e.employmentId.slice(0, 8)}${e.status && e.status !== 'ACTIVE' ? ` · ${e.status}` : ''}` }))}
    />
  );
}
