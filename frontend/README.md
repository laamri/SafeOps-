# Tiko — frontend (v2, prototype)

React/Vite, in French. **PROTOTYPE**: data comes from an in-memory store in the browser
(`src/api-memory.ts`, saved in localStorage). There is no backend call and no real login yet.

## Run it

With Node.js 20.19+:

```bash
npm install
npm run dev
```

Without Node, with Docker only (from this `frontend` folder):

```bash
docker run --rm -it -p 5173:5173 -v "${PWD}:/app" -v /app/node_modules -w /app node:26-alpine sh -c "npm ci && npx vite --host 0.0.0.0"
```

Then open http://localhost:5173.

## Checks

| Command | What it proves |
|---|---|
| `npm run typecheck` | TypeScript types |
| `npm run build` | production build |
| `npm test` | the rules, run against `api.ts` (Vitest): downgrade, plan blocks, Casablanca clock, pay button, audit and error codes |
| `npm run test:mobile` | public customer pages at 375 px (Playwright, Chromium): no sideways scroll, 44 px tap targets, no text under 12 px |

Without Node, with Docker (from this folder):

```bash
docker run --rm -v "${PWD}:/app" -v tiko-fe-nm:/app/node_modules -w /app node:26-alpine sh -c "npm ci && npm run typecheck && npm test"
docker run --rm -v "${PWD}:/app" -v tiko-fe-nm-pw:/app/node_modules -w /app mcr.microsoft.com/playwright:v1.49.1-jammy sh -c "npm ci && npm run test:mobile"
```

Dates: everything uses `src/clock.ts` (the date in Africa/Casablanca, from the time-zone data). Never
read the browser's calendar (`getDate()`...) elsewhere: a test fails if you do.

## Where things are

| Path | What |
|---|---|
| `src/App.tsx` | routes only |
| `src/landing/` | B2B showcase and plan cards |
| `src/signup/` | signup: type, plan, admin account, e-mail, Stripe test page, activation, onboarding |
| `src/org/` | organization space: dashboard, counter, appointments, queues, sites, team, plan, audit |
| `src/customer/` | public pages without account: `/q/:code`, `/t/:id`, `/q/:code/rdv`, `/rdv/:token` |
| `src/platform/` | platform console (SUPER_ADMIN, SUPPORT) |
| `src/shared/` | components, data hook, PROTOTYPE scenario panel |
| `src/i18n/fr.ts` | every text (keys) and the 3 vocabulary sets: clinic, agency, counter |
| `src/api.ts` | **the only data layer** used by screens: types, error codes, functions |
| `src/api-memory.ts` | PROTOTYPE in-memory backend behind `api.ts` |
| `src/index.css`, `tiko.css`, `workspace.css`, `v2.css` | theme and styles |

## Connecting the real backend

Rewrite the functions of `api` in `src/api.ts` with `fetch()` calls that return the same types
and throw `ApiError(status, code)` with the same codes. Screens do not change. Then delete
`src/api-memory.ts`, the `prototype` part of `api`, and `src/shared/ScenarioSwitcher.tsx`.
The server must enforce everything the in-memory store enforces today (roles, plan limits,
module 403s, organization status): the screens are not a security layer.
