import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { APPRAISAL_NS } from './i18n';

const COLOR: Record<string, string> = {
  DRAFT: 'default',
  SELF_REVIEW: 'blue',
  MANAGER_REVIEW: 'gold',
  CALIBRATION: 'purple',
  FINALISED: 'green',
  CANCELLED: 'default',
};

/** The status of one appraisal (`hr.appraisal.status`). */
export function AppraisalStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(APPRAISAL_NS);
  return <Tag color={COLOR[status]}>{t(`appraisalStatuses.${status}`, { defaultValue: status })}</Tag>;
}
