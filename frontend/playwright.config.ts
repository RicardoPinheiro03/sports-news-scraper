import { defineConfig, devices } from '@playwright/test';

// Two test runs at the same time need different ports.
const PORT = Number(process.env.E2E_PORT ?? 4173);
const DEMO = `http://localhost:${PORT}`;
const REAL = `http://localhost:${PORT + 1}`;

// The other tests use the demo build.
const REAL_BUILD_TESTS = ['real-build.spec.ts', 'session.spec.ts'];

export default defineConfig({
  testDir: 'e2e',
  forbidOnly: Boolean(process.env.CI),
  use: { locale: 'pt-PT' },
  projects: [
    {
      name: 'phone',
      testIgnore: REAL_BUILD_TESTS,
      use: { ...devices['Pixel 7'], baseURL: DEMO },
    },
    {
      name: 'desktop',
      testIgnore: REAL_BUILD_TESTS,
      use: { ...devices['Desktop Chrome'], baseURL: DEMO },
    },
    {
      name: 'real-build',
      testMatch: REAL_BUILD_TESTS,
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
