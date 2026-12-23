import { defineConfig, devices } from '@playwright/test';

// Against the real stack: E2E_BASE_URL=http://localhost:8080 npm run e2e (the edge serves the PWA).
// Without it, the test starts a stand-in edge (e2e/mock-edge.mjs) and serves the production build.
const external = process.env['E2E_BASE_URL'];
const mock = process.env['MOCK_PORT'] ?? '8099';
const web = process.env['WEB_PORT'] ?? '4173';
const baseURL = external ?? `http://127.0.0.1:${web}`;

export default defineConfig({
  testDir: './e2e',
  timeout: 45_000,
  retries: 0,
  // One stand-in edge holds the state of every test, so the files run one after the other.
  workers: 1,
  reporter: [['list']],
  use: { baseURL, trace: 'retain-on-failure' },
  projects: [{ name: 'phone', use: { ...devices['Pixel 7'], viewport: { width: 390, height: 844 } } }],
  ...(external
    ? {}
    : {
        webServer: [
          { command: 'node e2e/mock-edge.mjs', url: `http://127.0.0.1:${mock}/v1/home`, reuseExistingServer: false, ignoreHTTPSErrors: true, stdout: 'ignore', timeout: 15_000, gracefulShutdown: { signal: 'SIGTERM', timeout: 500 } },
          { command: `EDGE_URL=http://127.0.0.1:${mock} npx vite preview --host 127.0.0.1 --strictPort --port ${web}`, url: `http://127.0.0.1:${web}`, reuseExistingServer: false, timeout: 30_000 },
        ],
      }),
});
