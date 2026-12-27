# customer-web

The Harbour Bank customer app: a React and TypeScript PWA, built with Vite. The look follows the approved prototype in `design/prototype/` (tokens in `src/styles/tokens.css`).

POC scope: sign in, home with balances, transfer between own accounts with the result pushed to the screen. Other tabs show a "coming soon" state.

## Run

    npm ci
    npm run dev        # proxies /v1 to the edge, default http://localhost:8080 (EDGE_URL to change)
    npm run build      # type-check and production bundle in dist/
    npm test           # Vitest and Testing Library, API mocked with MSW
    npm run e2e        # Playwright; starts a stand-in edge (e2e/mock-edge.mjs) unless E2E_BASE_URL is set
    npm run shots      # screenshots at 390x844 and 1440x900 into design/pwa-build/

Every pull request runs the type check, the unit tests, the build and the browser tests in the `web` job of `ci.yml`. A failed run keeps the Playwright report for 3 days. The picture tests (`SHOTS`, `SHOTS57`, `SHOTS642`) are skipped there.

Against the real stack: `E2E_BASE_URL=http://localhost:8080 npm run e2e`.

## API client

Types come from `experience/customer-bff/api/openapi.yaml` and `experience/payments-bff/api/openapi.yaml`: `npm run gen:api`. The generated files are committed. The session is the BFF cookie; the app holds no token. Money is `amountMinor` plus currency and is formatted with integer arithmetic only. Every payment POST carries an `Idempotency-Key` minted once per intent. The service worker caches the shell only and never `/v1/**`.
