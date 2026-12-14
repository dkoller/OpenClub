import { test, expect } from '@playwright/test';

// After each demo deploy (deploy-acpt.yml): sign in to the LIVE demo with a synthetic member account through its
// real identity provider, read a few member routes, sign out. Read-only: it changes no club data.
test('live demo: a member signs in, sees the club and their events, and signs out', async ({ page, context, baseURL }) => {
  const email = process.env.OPENCLUB_LIVE_TEST_EMAIL;
  const password = process.env.OPENCLUB_LIVE_TEST_PASSWORD;
  if (!email || !password) throw new Error('OPENCLUB_LIVE_TEST_EMAIL and OPENCLUB_LIVE_TEST_PASSWORD are required');

  await page.goto('/');
  await page.locator('#language').selectOption('en');
  await page.getByRole('link', { name: 'Sign in' }).click();

  // Rauthy asks for the email first, then the password.
  await page.locator('input[type="email"]').fill(email);
  await page.locator('form').getByRole('button', { name: 'Login', exact: true }).click();
  await page.locator('input[type="password"]:visible').fill(password);
  await Promise.all([
    page.waitForURL((url) => url.origin === new URL(baseURL).origin),
    page.locator('form').getByRole('button', { name: 'Login', exact: true }).click(),
  ]);

  for (const route of ['/api/v1/auth/me', '/api/v1/club', '/api/v1/me/events']) {
    const response = await context.request.get(route);
    expect(response.status(), route).toBe(200);
  }
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible();

  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible();
  expect((await context.request.get('/api/v1/auth/me')).status()).toBe(401);
});
