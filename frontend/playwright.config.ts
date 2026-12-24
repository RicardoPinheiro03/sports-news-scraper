import { defineConfig, devices } from '@playwright/test';

const DEMO = 'http://localhost:4173';
const REAL = 'http://localhost:4174';

export default defineConfig({
  testDir: 'e2e',
  forbidOnly: Boolean(process.env.CI),
  use: { locale: 'pt-PT' },
  projects: [
    {
      name: 'phone',
      testMatch: 'demo.spec.ts',
      use: { ...devices['Pixel 7'], baseURL: DEMO },
    },
    {
      name: 'desktop',
      testMatch: 'demo.spec.ts',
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
      command: 'npm run build:demo && npm run preview -- --mode demo --port 4173 --strictPort',
      url: DEMO,
      reuseExistingServer: false,
    },
    {
      command: 'npm run build && npm run preview -- --port 4174 --strictPort',
      url: REAL,
      reuseExistingServer: false,
    },
  ],
});
