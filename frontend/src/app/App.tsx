import { useEffect, useMemo } from 'react';
import { RouterProvider } from '@tanstack/react-router';
import { createQueryClient, onUnauthenticated } from '@/shared/api';
import { meQueryOptions } from '@/shared/auth';
import { changeLanguage, storedLanguage, toUiLanguage } from '@/shared/i18n';
import { mergeRegistries, ShellRegistryProvider } from '@/shared/navigation';
import { coreRegistry } from '@/modules/core';
import { peopleRegistry } from '@/modules/people';
import { attendanceRegistry } from '@/modules/time-attendance';
import { payrollRegistry } from '@/modules/payroll';
import { recruitmentRegistry } from '@/modules/recruitment';
import { saasRegistry } from '@/modules/saas';
import { AppProviders } from './providers';
import { createAppRouter } from './router';

export function App() {
  const queryClient = useMemo(() => createQueryClient(), []);
  const router = useMemo(() => createAppRouter(queryClient), [queryClient]);
  const registry = useMemo(() => mergeRegistries([coreRegistry, peopleRegistry, attendanceRegistry, payrollRegistry, recruitmentRegistry, saasRegistry]), []);

  useEffect(() => {
    // A 401: drop the cached /me and send the user to the login page. Only a session that existed (a /me was loaded)
    // can have expired; a first, anonymous visit goes to the login page without the "session expired" note (FE-BUG-001).
    return onUnauthenticated(() => {
      const hadSession = queryClient.getQueryData(meQueryOptions().queryKey) != null;
      queryClient.removeQueries({ queryKey: meQueryOptions().queryKey });
      const redirect = router.state.location.href;
      void router.navigate({
        to: '/login',
        search: hadSession ? { redirect, reason: 'unauthenticated' } : { redirect },
      });
    });
  }, [queryClient, router]);

  useEffect(() => {
    // UI language follows the user's locale from /me (NFR-SAAS-013), unless the user picked one on this browser
    // (FE-BUG-017). Only the /me query itself counts: ['core','me','check',…] answers carry no locale.
    const meKey = meQueryOptions().queryKey;
    const unsubscribe = queryClient.getQueryCache().subscribe((event) => {
      const key = event.query.queryKey;
      if (event.type !== 'updated' || key.length !== meKey.length || key[0] !== meKey[0] || key[1] !== meKey[1]) return;
      if (!event.query.state.data) return;
      const locale = (event.query.state.data as { locale?: string }).locale;
      void changeLanguage(storedLanguage() ?? toUiLanguage(locale));
    });
    return unsubscribe;
  }, [queryClient]);

  return (
    <AppProviders queryClient={queryClient}>
      <ShellRegistryProvider registry={registry}>
        <RouterProvider router={router} />
      </ShellRegistryProvider>
    </AppProviders>
  );
}
