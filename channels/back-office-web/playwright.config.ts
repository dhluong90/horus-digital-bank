import { defineConfig } from '@playwright/test';

// Without E2E_BASE_URL the test starts a stand-in for Keycloak and `payments` (e2e/mock-ops.mjs) and serves the production build.
// MOCK_PORT and WEB_PORT choose the ports, so two runs never meet on one.
const external = process.env['E2E_BASE_URL'];
const mock = process.env['MOCK_PORT'] ?? '8199';
const web = process.env['WEB_PORT'] ?? '4174';
const baseURL = external ?? `http://127.0.0.1:${web}`;

export default defineConfig({
  testDir: './e2e',
  timeout: 45_000,
  retries: 0,
  // One stand-in holds the state of every test, so the files run one after the other.
  workers: 1,
  reporter: [['list']],
  use: { baseURL, trace: 'off', viewport: { width: 1440, height: 900 } },
  projects: [
    { name: 'laptop', testIgnore: /session-end\.spec\.ts/ },
    // The browser's own default switches off the back/forward cache; this project leaves it on, as a person's browser has it.
    { name: 'bfcache', testMatch: /session-end\.spec\.ts/, use: { channel: 'chromium', launchOptions: { ignoreDefaultArgs: ['--disable-back-forward-cache'], args: ['--enable-features=BackForwardCache'] } } },
  ],
  ...(external
    ? {}
    : {
        webServer: [
          { command: 'node e2e/mock-ops.mjs', url: `http://127.0.0.1:${mock}/config.json`, reuseExistingServer: false, stdout: 'ignore', timeout: 15_000, gracefulShutdown: { signal: 'SIGTERM', timeout: 500 } },
          { command: `EDGE_URL=http://127.0.0.1:${mock} npx vite preview --host 127.0.0.1 --strictPort --port ${web}`, url: `http://127.0.0.1:${web}`, reuseExistingServer: false, timeout: 30_000 },
        ],
      }),
});
