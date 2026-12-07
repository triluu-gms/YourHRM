import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { PitReportsPage } from './PitReportsPage';
import { PitDeclarationsPage } from './PitDeclarationsPage';
import { PitFinalisationPage } from './PitFinalisationPage';
import { AuthorisationsPage } from './AuthorisationsPage';
import { PitCommitmentsPage } from './PitCommitmentsPage';
import { ResidencyChecksPage } from './ResidencyChecksPage';
import { PitCertificatesPage } from './PitCertificatesPage';
import { CasualIncomePage } from './CasualIncomePage';
import './i18n';

/** PIT (EP-PAY-07). Paths match `menu.ts`. ESS screens (`/pit/ess/*`) belong to the employee workspace, not here. */
const route = (path: string, permission: string, component: () => React.JSX.Element) =>
  createRoute({ getParentRoute: () => adminRoute, path, beforeLoad: requirePermission(permission), component });

export const pitRoutes: AnyRoute[] = [
  route('/payroll/pit/reports', P.PIT_VIEW, PitReportsPage),
  route('/payroll/pit/declarations', P.PIT_DECLARATION, PitDeclarationsPage),
  route('/payroll/pit/finalisation', P.PIT_DECLARATION, PitFinalisationPage),
  route('/payroll/pit/authorisations', P.PIT_VIEW, AuthorisationsPage),
  route('/payroll/pit/commitments', P.PIT_VIEW, PitCommitmentsPage),
  route('/payroll/pit/residency', P.PIT_VIEW, ResidencyChecksPage),
  route('/payroll/pit/certificates', P.PIT_DECLARATION, PitCertificatesPage),
  route('/payroll/casual-income', P.PIT_VIEW, CasualIncomePage),
];
