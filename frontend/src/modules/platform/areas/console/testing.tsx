import { Suspense } from 'react';
import { render } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { RouterProvider, createMemoryHistory, createRouter } from '@tanstack/react-router';
import { App as AntApp, ConfigProvider } from 'antd';
import { http, HttpResponse } from 'msw';
import { rootRoute } from '@/shared/routing';
import { platformRouteTree } from '../../index';
import type { PlatformSession } from './session';

/** Test helpers of the console slice: the real `/platform` route tree (guards included) on a memory history. */
export const OPERATOR_ID = '018f0000-0000-7000-8000-0000000000a3';

export function operator(roles: string[], extra: Partial<PlatformSession> = {}): PlatformSession {
  return { authenticated: true, username: 'op.test', name: 'Test Operator', operatorId: OPERATOR_ID, roles, ...extra };
}

/** MSW handler for `GET /bff/platform/session`. */
export function sessionHandler(session: PlatformSession | { authenticated: false }) {
  return http.get('http://localhost:3000/bff/platform/session', () =>
    HttpResponse.json(session.authenticated ? session : { authenticated: false, roles: [] }),
  );
}

export function renderConsole(path: string) {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: 0 }, mutations: { retry: false } },
  });
  const router = createRouter({
    routeTree: rootRoute.addChildren([platformRouteTree]),
    history: createMemoryHistory({ initialEntries: [path] }),
    context: { queryClient },
  });
  const result = render(
    <QueryClientProvider client={queryClient}>
      <ConfigProvider>
        <AntApp>
          <Suspense fallback={<div>loading</div>}>
            {/* eslint-disable-next-line @typescript-eslint/no-explicit-any */}
            <RouterProvider router={router as any} />
          </Suspense>
        </AntApp>
      </ConfigProvider>
    </QueryClientProvider>,
  );
  return { ...result, router, queryClient };
}
