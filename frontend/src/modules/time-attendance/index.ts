import type { ShellRegistry } from '@/shared/navigation';
import { attendanceMenu } from './menu';
import { calendarsRoutes } from './areas/calendars/routes';
import { schedulesRoutes } from './areas/schedules/routes';
import { devicesRoutes } from './areas/devices/routes';
import { timesheetsRoutes } from './areas/timesheets/routes';
import { leaveRoutes } from './areas/leave/routes';
import { overtimeRoutes } from './areas/overtime/routes';
import { periodsRoutes } from './areas/periods/routes';
import { reportsRoutes } from './areas/reports/routes';
import { essRoutes } from './areas/ess/routes';
// Dev2 ta-p2
import { captureRoutes } from './areas/capture/routes';
import './common/i18n';
import { LeaveWorkflowPanel } from './areas/leave/LeaveRequestFiles';

/** What the Time & Attendance module plugs into the app: menu + routes under the admin shell. */
export const attendanceRegistry: Partial<ShellRegistry> = {
  menu: attendanceMenu,
  // ATT-061: the line manager approving a leave request sees its files in Core's task drawer / request detail
  workflowSubjectPanels: { 'att.leave_request': LeaveWorkflowPanel },
};

export const attendanceRoutes = [
  ...calendarsRoutes,
  ...schedulesRoutes,
  ...devicesRoutes,
  ...timesheetsRoutes,
  ...leaveRoutes,
  ...overtimeRoutes,
  ...periodsRoutes,
  ...reportsRoutes,
  ...essRoutes,
  // Dev2 ta-p2
  ...captureRoutes,
];
