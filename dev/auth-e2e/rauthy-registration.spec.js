import { test, expect } from '@playwright/test';

// Owner decision 89 (2026-12-02): members create their own sign-in at Rauthy. Registration is open only where
// Rauthy can send email (compose.rauthy-email.demo.yaml; here compose.rauthy.eval.yaml with Mailpit), because
// Rauthy confirms the address by emailing the link that sets the password. A new account sees nothing of the club
// until it accepts an invitation; that part is covered by rauthy-invitation.spec.js.
const inbox = 'http://127.0.0.1:8025';

// Never print message contents or links.
async function messagesFor(request, address) {
  const res = await request.get(`${inbox}/api/v1/messages`);
  if (!res.ok()) return 0;
  const list = await res.json();
  return (list.messages ?? []).filter(summary => summary.To?.some(to => to.Address === address)).length;
}

test('Rauthy: a new person registers on the sign-in page and receives the email that sets the password', async ({ page, request }) => {
  test.setTimeout(60000);
  page.setDefaultTimeout(15000);
  const address = `openclub-register-${Date.now()}@example.invalid`;

  await page.goto('https://localhost:8443/auth/v1/users/register');
  await page.locator('input[name="email"]').fill(address);
  await page.locator('input[name="given_name"]').fill('Synthetic');
  const family = page.locator('input[name="family_name"]');
  if (await family.count()) await family.fill('Registrant');
  // Rauthy solves a proof of work in the browser before it accepts the form.
  const [registration] = await Promise.all([
    page.waitForResponse(response => response.url().includes('/auth/v1/users/register') && response.request().method() === 'POST', { timeout: 30000 }),
    page.getByRole('button', { name: 'Register', exact: true }).click(),
  ]);
  expect(registration.status(), 'Rauthy must accept the open registration').toBeLessThan(300);
  await expect.poll(() => messagesFor(request, address), {
    timeout: 20000, message: 'no confirmation email for the new address',
  }).toBeGreaterThan(0);
  // The email is the one that sets the password: its link opens Rauthy's "New Account" page, where choosing a
  // password account shows the field to set it.
  const link = await signInLink(request, address);
  expect(link, 'the email links to the sign-in service').toBeTruthy();
  await page.goto(link);
  await expect(page.getByRole('heading', { name: 'New Account', level: 1 })).toBeVisible();
  await page.getByRole('button', { name: 'Password', exact: true }).click();
  await expect(page.locator('input[type="password"]').first()).toBeVisible();
});

// The first link in the newest email to [address] that points at the sign-in service (never printed).
async function signInLink(request, address) {
  const list = await (await request.get(`${inbox}/api/v1/messages`)).json();
  const summary = (list.messages ?? []).find(item => item.To?.some(to => to.Address === address));
  if (!summary) return null;
  const message = await (await request.get(`${inbox}/api/v1/message/${encodeURIComponent(summary.ID)}`)).json();
  const found = `${message.Text ?? ''} ${message.HTML ?? ''}`.match(/https?:\/\/[^\s"'<>\/]+\/auth\/v1\/users\/[^\s"'<>]+/);
  return found ? found[0].replace(/&amp;/g, '&') : null;
}
