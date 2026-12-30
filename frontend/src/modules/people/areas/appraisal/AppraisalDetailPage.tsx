import type { UUID } from '@/shared/api';
import { useTranslation } from 'react-i18next';
import { AppraisalDetailView } from './AppraisalDetailView';
import { APPRAISAL_NS } from './i18n';

/** An appraisal as its line manager / HR sees it (`/people/appraisals/$appraisalId`). */
export function AppraisalDetailPage({ appraisalId }: { appraisalId: UUID }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  return <AppraisalDetailView actor="MANAGER" appraisalId={appraisalId} breadcrumb={[{ label: ta('team.title'), to: '/people/mss/appraisals' }]} />;
}

/** My own appraisal (ESS, `/people/me/appraisals/$appraisalId`): goals, check-ins and the self review. */
export function MyAppraisalDetailPage({ appraisalId }: { appraisalId: UUID }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  return <AppraisalDetailView actor="SELF" appraisalId={appraisalId} breadcrumb={[{ label: ta('mine.title'), to: '/people/me/appraisals' }]} />;
}
