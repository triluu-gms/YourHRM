import { Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { UnknownRef } from '@/shared/components';
import { GradeName, LegalEntityName, usePayGroupsLookup } from '../../common';
import type { Criteria } from './api';
import { STRUCTURES_NS } from './i18n';

function PayGroupCode({ id }: { id: string }) {
  const q = usePayGroupsLookup();
  return <>{q.data?.find((g) => g.id === id)?.code ?? (q.isPending ? null : <UnknownRef />)}</>;
}

/** The non-empty criteria of a structure as tags ("any employee" when none). */
export function CriteriaSummary({ criteria }: { criteria: Criteria }) {
  const { t } = useTranslation(STRUCTURES_NS);
  const tags = [
    criteria.legalEntityId ? <Tag key="le"><LegalEntityName id={criteria.legalEntityId} /></Tag> : null,
    criteria.payGroupId ? <Tag key="pg">{t('field.payGroup')}: <PayGroupCode id={criteria.payGroupId} /></Tag> : null,
    criteria.gradeId ? <Tag key="g">{t('field.grade')}: <GradeName id={criteria.gradeId} /></Tag> : null,
    criteria.employeeCategoryCode ? <Tag key="ec">{t('field.employeeCategory')}: {criteria.employeeCategoryCode}</Tag> : null,
    criteria.workerCategoryCode ? <Tag key="wc">{t('field.workerCategory')}: {criteria.workerCategoryCode}</Tag> : null,
    criteria.contractTypeCode ? <Tag key="ct">{t('field.contractType')}: {criteria.contractTypeCode}</Tag> : null,
  ].filter(Boolean);
  if (tags.length === 0) return <Typography.Text type="secondary">{t('structure.anyEmployee')}</Typography.Text>;
  return <Space size={[0, 4]} wrap>{tags}</Space>;
}
