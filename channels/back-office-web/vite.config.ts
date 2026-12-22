/// <reference types="vitest/config" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// The browser sees one origin. In a deployment a gateway serves the bundle and routes /api/v1 to `payments`,
// /realms to Keycloak and /config.json to the runtime settings (D-141: payments directly, not payments-bff).
// In `npm run dev` and `npm run preview` the same routes go to EDGE_URL (default http://localhost:8080).
const edge = process.env['EDGE_URL'] ?? 'http://localhost:8080';
const routes = { '/api/v1': { target: edge }, '/realms': { target: edge }, '/config.json': { target: edge } };

export default defineConfig({
  plugins: [react()],
  server: { port: 5174, proxy: routes },
  preview: { port: 4174, proxy: routes },
  test: { environment: 'jsdom', setupFiles: ['./src/test/setup.ts'], include: ['src/**/*.test.{ts,tsx}'], css: false },
});
