/// <reference types="vitest/config" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// The browser sees one origin: in the demo stack the edge serves the bundle and routes /v1/**.
// In `npm run dev` the same routes are proxied to the edge (default http://localhost:8080).
const edge = process.env['EDGE_URL'] ?? 'http://localhost:8080';

export default defineConfig({
  plugins: [react()],
  server: { port: 5173, proxy: { '/v1': { target: edge, changeOrigin: false } } },
  preview: { port: 4173, proxy: { '/v1': { target: edge, changeOrigin: false } } },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    css: false,
  },
});
