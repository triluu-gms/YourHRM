/** Paths of the ESS slice; `routes.tsx` and `index.ts` (menu) read them. */
export const ESS_PATHS = {
  account: '/saas/me/account',
  privacy: '/saas/me/privacy',
  /** Restricted landing page of a former employee after the e-mail code sign-in (US-SAAS-027). */
  leaverHome: '/saas/me/former-employee',
  /** Public: outside the authenticated shell. */
  leaverLogin: '/leaver/login',
} as const;
