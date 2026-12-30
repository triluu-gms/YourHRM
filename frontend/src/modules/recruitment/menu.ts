import type { MenuEntry } from '@/shared/navigation';
import { planningMenu } from './areas/planning/menu';
import { candidatesMenu } from './areas/candidates/menu';
import { selectionMenu } from './areas/selection/menu';
import { hiringMenu } from './areas/hiring/menu';

/** Recruitment's contribution to the admin menu: each area owns its own entries (`areas/<area>/menu.ts`). */
export const recruitmentMenu: MenuEntry[] = [...planningMenu, ...candidatesMenu, ...selectionMenu, ...hiringMenu];
