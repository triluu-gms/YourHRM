# YourHRM frontend

Admin web + ESS web in one React codebase (ADR-0013): React 19, TypeScript 5, Vite, Ant Design 5, TanStack Query +
TanStack Router, react-i18next (ICU), Vitest + Testing Library + MSW. The SPA runs behind the BFF (ADR-0014):
same-origin calls, HttpOnly cookie, never a token in JavaScript.

## Run

```powershell
cd frontend
npm install
copy .env.example .env          # adjust YHRM_API_URL / Keycloak if needed
npm run dev                     # http://localhost:5173
```

The dev server emulates `hrm-bff` (`dev/bff-plugin.ts`): the login form posts to `/bff/login`, which exchanges the
credentials with Keycloak (realm `yourhrm`, client `yourhrm-web`, direct access grant) and keeps the token in the dev
server's memory; `/api/**` is proxied to the backend (`YHRM_API_URL`, default `http://localhost:8080`) with the
`Authorization` header added. Without a Keycloak realm you can set `YHRM_DEV_TOKEN` to a JWT the backend accepts.
The backend needs a tenant and a `core.user_account` whose `identity_id` equals the token's `sub`, and a role
assignment that grants the Core permissions (see `backend/` and `infra/docker/README.md`).

### Redirect login: step-up, Keycloak actions, former employees

`GET /bff/login?redirect=…` with `acr_values`, `kc_action` or `login_hint` runs the authorization-code flow (PKCE)
against Keycloak and comes back through `GET /bff/callback` with a new session (`shared/auth`: `reauthenticate`,
`idpLoginUrl`):
- `acr_values=step-up` (+ `max_age=0`): a fresh second factor for 403 `step-up-required` (bank files, MFA reset, ESS
  bank account); the token carries `acr`=step-up (realm attribute `acr.loa.map`, level 2) and a new `auth_time`;
- `kc_action=UPDATE_PASSWORD | CONFIGURE_TOTP`: the ESS account page's password change and authenticator set-up;
- `login_hint=<personal e-mail>`: the former-employee sign-in (`/leaver/login`, US-SAAS-027); the one-time code is
  Keycloak's e-mail OTP authenticator (SP-8).
Without those parameters, or with a static dev token (which cannot step up), it sends the browser to the SPA login form
(`reason=step-up-unavailable` when something was asked for). `/bff/platform/login` does the same for operators.

### Operator console (`/platform/**`)

The operator back-office (BR-SAAS-032/033, US-SAAS-013) is a second shell with its own login page
(`/platform/login`) and its own session, separate from the tenant one: the dev BFF keeps it under the cookie
`yhrm_ops_sid` and answers `GET /bff/platform/session`, `POST /bff/platform/login` and `POST /bff/platform/logout`.
It signs operators in against the operator realm (`YHRM_PLATFORM_KEYCLOAK_ISSUER`, default
`http://localhost:8180/realms/yourhrm-ops`, client `YHRM_PLATFORM_KEYCLOAK_CLIENT_ID`, default `yourhrm-ops-web`), or
attaches `YHRM_DEV_PLATFORM_TOKEN` when that is set. `/api/v1/platform/**` is proxied with the operator token only,
never the tenant one; without an operator session it answers 401 even when a tenant is signed in. There is no `/me`
for operators: `/bff/platform/session` returns `{ authenticated, username, name, operatorId, roles }`, the roles being
the token's `realm_access.roles`, and the console filters its menu and routes by them (the backend stays
authoritative). Dev users and roles: `infra/docker/README.md` ("Keycloak realms"); the backend needs
`yhrm.platform.jwt.issuer-uri` (set in `application-dev.yml`).

Other scripts: `npm run typecheck`, `npm run lint`, `npm test`, `npm run build`.

## Structure

```
src/app/          providers (Query, AntD theme/locale, i18n), router composition, App
src/shared/       api client (RFC 9457 problems, Page<T>), auth (/me, guards, PermissionGate), routing base,
                  layouts (AdminLayout, LoginPage), components (DataTable, FormDrawer, HistoryDrawer, AsOfPicker,
                  MaskedField, MoneyInput, StatusTag, PageHeader…), i18n (common ns), navigation (menu registry)
src/modules/<m>/  one folder per backend module; `index.ts` exports the module's shell registry + routes
src/modules/platform/  operator console: own shell (`shell.tsx`), role-based menu (`menu.ts`), areas console/content
src/modules/core/ permissions.ts, menu.ts, i18n/, areas/<area>/{api.ts,queries.ts,pages,routes.tsx,i18n}
src/test/         Vitest setup, MSW server + fixtures, renderPage()
dev/              dev BFF Vite plugin
```

Rules (enforced by `eslint-plugin-boundaries`): a module imports only `shared` and itself; `shared` never imports a
module; only `app` wires modules together. A module plugs into the shell through its registry (menu entries,
header widgets) and by exporting routes created with `getParentRoute: () => adminRoute` (`@/shared/routing`).

## Conventions

- API types mirror the backend records 1:1 (`backend/src/modules/core/.../web/*Controller.java` and the
  `*Service` records). Lists are `Page<T>` (`items,page,size,total`, 0-based page). Errors are `ApiProblem`
  with `code` (`stale-version`, `validation-failed`, …) and are shown with `<ProblemAlert>` / `useFeedback()`.
- Every PUT carries `version` (optimistic locking). Effective-dated records (ADR-0024): list "as of" a date
  (`<AsOfPicker>`), detail shows the current version, `<HistoryDrawer>` the versions, "New version" creates one.
- Permissions: `requirePermission(...)` in a route's `beforeLoad`, `<PermissionGate anyOf=…>` around actions.
  Codes live in `modules/core/permissions.ts`. The backend remains authoritative.
- Dates `dd/MM/yyyy`, instants in Asia/Ho_Chi_Minh, VND without decimals (`shared/format.ts`).
- i18n: vi default, en; `common` namespace for shared words, one namespace per area (`core-users`, …) registered
  with `registerNamespace`. Never hard-code UI text.
- Forms use Ant Design `Form` (validation rules + server field errors); Zod is used for route search params.
  This is a pragmatic deviation from ADR-0013's React Hook Form; revisit if forms outgrow AntD Form.
- Tests: `renderPage(<Page/>)` from `src/test/render.tsx` with MSW handlers (`src/test/server.ts`); the `/me`
  fixture is a tenant owner with every Core permission (`meWith(...)` for a reduced set).

## Not yet

- Generated client from OpenAPI (orval) — the backend has no springdoc yet; types are hand-written.
- ESS shell, Storybook, Playwright, axe checks.
