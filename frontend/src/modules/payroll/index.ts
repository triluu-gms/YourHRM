import type { ShellRegistry } from '@/shared/navigation';
import { payrollMenu } from './menu';
import { jobsRoutes } from './areas/jobs/routes';
import { componentsRoutes } from './areas/components/routes';
import { formulasRoutes } from './areas/formulas/routes';
import { payGroupsRoutes } from './areas/pay-groups/routes';
import { structuresRoutes } from './areas/structures/routes';
import { inputsRoutes } from './areas/inputs/routes';
import { runsRoutes } from './areas/runs/routes';
import { payslipsRoutes } from './areas/payslips/routes';
import { bankFilesRoutes } from './areas/bank-files/routes';
import { glRoutes } from './areas/gl/routes';
import { loansRoutes } from './areas/loans/routes';
import { payEssRoutes } from './areas/ess/routes';
import { goLiveRoutes } from './areas/go-live/routes';
import './common/i18n';
// wave 4: statutory and off-cycle
import { insuranceRoutes } from './areas/insurance/routes';
import { pitRoutes } from './areas/pit/routes';
import { retroRoutes } from './areas/retro/routes';
import { settlementRoutes } from './areas/settlement/routes';
// Dev2 pay-p2
import { runControlRoutes } from './areas/run-control/routes';
// Dev1 pay-p2: cost allocation, starter template, FX, net scope, cost estimate
import { costingRoutes } from './areas/costing/routes';
// Dev3 pay-p2: statutory SI / PIT
import { statutory2Routes } from './areas/statutory2/routes';
// Dev4 pay-p2: advances, payment methods
import { advancesRoutes } from './areas/advances/routes';
import { paymentMethodsRoutes } from './areas/payment-methods/routes';
import { peopleEventsRoutes } from './areas/people-events/routes';

/** What the Payroll module plugs into the app: menu + routes under the admin shell. */
export const payrollRegistry: Partial<ShellRegistry> = {
  menu: payrollMenu,
};

export const payrollRoutes = [...componentsRoutes, ...formulasRoutes, ...payGroupsRoutes, ...structuresRoutes, ...inputsRoutes, ...runsRoutes, ...jobsRoutes, ...payslipsRoutes, ...bankFilesRoutes, ...glRoutes, ...loansRoutes, ...payEssRoutes, ...insuranceRoutes, ...pitRoutes, ...retroRoutes, ...settlementRoutes, ...goLiveRoutes, ...runControlRoutes, ...costingRoutes, ...statutory2Routes, ...advancesRoutes, ...paymentMethodsRoutes, ...peopleEventsRoutes];

