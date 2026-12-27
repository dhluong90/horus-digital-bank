# Back office web

Operations console for payments: repair queue, approvals (limits, switches, blocks, repairs), search and trace, evidence export, and match with the hub. It calls `payments` directly with scope plus role (D-141).

- `npm run dev` runs against `EDGE_URL` (Vite proxy for `/api/v1`, `/realms`, `/config.json`).
- `npm run gen:api` regenerates `src/api/generated/payments.d.ts` from the payments OpenAPI.
- `npm test` runs Vitest. `npm run e2e` runs Playwright against a stand-in Keycloak and payments (`e2e/mock-ops.mjs`); set `MOCK_PORT` and `WEB_PORT`.
- `SHOTS=1 npx playwright test e2e/screens.spec.ts` writes screenshots at 1440x900 and 1440x1200.
- Every pull request runs the type check, `npm test`, the build and `npm run e2e` in the `web` job of `ci.yml`. A failed run keeps the Playwright report for 3 days.

Screens and actions follow the token scopes and `/config.json`; the API enforces scope and role. Money is integer minor units.
