import { defineConfig } from '@playwright/test';

// The post-deploy check against the live demo (deploy-acpt.yml). Real TLS, no local CAs.
process.env.TZ = 'Europe/Zurich';

export default defineConfig({
  testDir: '.',
  testMatch: ['live-demo.spec.js'],
  workers: 1,
  retries: 0,
  timeout: 90000,
  reporter: 'line',
  use: {
    baseURL: process.env.OPENCLUB_LIVE_URL || 'https://openclub.danielkoller82.ch',
    timezoneId: 'Europe/Zurich',
    trace: 'off',
    screenshot: 'off',
    video: 'off',
  },
});
