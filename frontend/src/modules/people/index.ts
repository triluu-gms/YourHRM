import type { ShellRegistry } from '@/shared/navigation';
import { peopleMenu } from './menu';
import { employeesRoutes } from './areas/employees/routes';
import { personRoutes } from './areas/person/routes';
import { employmentRoutes } from './areas/employment/routes';
import { contractsRoutes } from './areas/contracts/routes';
import { familyRoutes } from './areas/family/routes';
import { complianceRoutes } from './areas/compliance/routes';
import { separationRoutes } from './areas/separation/routes';
import { reportsRoutes } from './areas/reports/routes';
import { essRoutes } from './areas/ess/routes';
// Dev2 ppl-p2
import { profileRoutes } from './areas/profile/routes';
import { documentsRoutes } from './areas/documents/routes';
// Dev3 ppl-p2
import { checklistsRoutes } from './areas/checklists/routes';
import { preboardingPublicRoutes, preboardingRoutes } from './areas/preboarding/routes';
import { disciplineRoutes } from './areas/discipline/routes';
import './areas/checklists/i18n';
import './areas/preboarding/i18n';
import './areas/discipline/i18n';
// Dev4 ppl-p2
import { appraisalRoutes } from './areas/appraisal/routes';
import { trainingRoutes } from './areas/training/routes';
import { expenseRoutes } from './areas/expense/routes';
import { organisationRoutes } from './areas/organisation/routes'; // Dev1 ppl-p2
import { handoffsRoutes } from './areas/handoffs/routes'; // P2C Dev2
import { familyMemberForm } from './areas/family/forms';
import './common/i18n';

/** What the People module plugs into the app: menu + routes under the admin shell. */
export const peopleRegistry: Partial<ShellRegistry> = {
  menu: peopleMenu,
  customizableForms: [familyMemberForm],
};

export const peopleRoutes = [
  ...employeesRoutes,
  ...personRoutes,
  ...employmentRoutes,
  ...contractsRoutes,
  ...familyRoutes,
  ...complianceRoutes,
  ...separationRoutes,
  ...reportsRoutes,
  ...essRoutes,
  ...profileRoutes,
  ...documentsRoutes,
  // Dev3 ppl-p2
  ...checklistsRoutes,
  ...preboardingRoutes,
  ...disciplineRoutes,
  // Dev4 ppl-p2
  ...appraisalRoutes,
  ...trainingRoutes,
  ...expenseRoutes,
  ...organisationRoutes, // Dev1 ppl-p2
  ...handoffsRoutes, // P2C Dev2
];

/** Public People pages outside the admin shell (no session): the pre-hire portal (BR-PPL-061). */
export const peoplePublicRoutes = [...preboardingPublicRoutes];
