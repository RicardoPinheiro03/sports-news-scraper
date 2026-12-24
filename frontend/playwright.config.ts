import { defineConfig, devices } from '@playwright/test';

// Two test runs at the same time need different ports.
const PORT = Number(process.env.E2E_PORT ?? 4173);
const DEMO = `http://localhost:${PORT}`;
const REAL = `http://localhost:${PORT + 1}`;

export default defineConfig({
  testDir: 'e2e',
  forbidOnly: Boolean(process.env.CI),
  use: { locale: 'pt-PT' },
  projects: [
    {
      name: 'phone',
      testIgnore: 'real-build.spec.ts',
      use: { ...devices['Pixel 7'], baseURL: DEMO },
    },
    {
      name: 'desktop',
      testIgnore: 'real-build.spec.ts',
      use: { ...devices['Desktop Chrome'], baseURL: DEMO },
    },
    {
      name: 'real-build',
      testMatch: 'real-build.spec.ts',
      use: { ...devices['Desktop Chrome'], baseURL: REAL },
    },
  ],
  webServer: [
    {
      command: `npm run build:demo && npm run preview -- --mode demo --port ${PORT} --strictPort`,
      url: DEMO,
      reuseExistingServer: false,
    },
    {
      command: `npm run build && npm run preview -- --port ${PORT + 1} --strictPort`,
      url: REAL,
      reuseExistingServer: false,
    },
  ],
});
