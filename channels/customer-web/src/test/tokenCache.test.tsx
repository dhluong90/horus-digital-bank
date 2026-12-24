import { afterAll, afterEach, beforeAll, expect, it } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClientProvider, useMutation, type QueryClient } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { createQueryClient } from '../api/queryClient';
import { DirectDebits } from '../features/giro/DirectDebits';

/* A step-up token is for one request. Once that request has its answer, the app's request cache must not keep it (#645). */
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const mandate = { mandateId: 'mdt_1', accountId: 'a1', billerId: 'b1', billerName: 'City Water', requestedLimit: sgd(30000), requestedAt: '2026-12-01T00:00:00Z', requestExpiresAt: '2099-12-08T00:00:00Z', suspended: false, cancelling: false, recentDebits: [], status: 'PENDING_APPROVAL' };
const server = setupServer(
  http.get('*/v1/payments/direct-debits', () => HttpResponse.json({ directDebits: [mandate] })),
  http.post('*/v1/payments/step-ups', () => HttpResponse.json({ challengeId: 'sup_1', action: 'X', method: 'SMS_OTP', status: 'PENDING', expiresAt: new Date(Date.now() + 300_000).toISOString(), attemptsRemaining: 3 }, { status: 201 })),
  http.post('*/v1/payments/step-ups/sup_1/verify', () => HttpResponse.json({ challengeId: 'sup_1', status: 'VERIFIED', stepUpToken: 'sut_secret' })),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterEach(() => { cleanup(); server.resetHandlers(); });
afterAll(() => server.close());

const kept = (client: QueryClient) => JSON.stringify(client.getMutationCache().getAll().map((m) => m.state));

it.each([
  ['done', () => HttpResponse.json({ ...mandate, status: 'ACTIVE', perDebitLimit: sgd(30000) }), 'Direct debit approved'],
  ['left without an answer', () => HttpResponse.error(), 'We did not get an answer'],
])('a request that is %s leaves no token behind, even while its screen is open', async (_, answer, heading) => {
  let sent = '';
  server.use(http.post(/:approve$/, async ({ request }) => { sent = await request.text(); return answer(); }));
  const client = createQueryClient();
  render(<QueryClientProvider client={client}><DirectDebits accounts={[]} onExit={() => undefined} /></QueryClientProvider>);
  await userEvent.click(await screen.findByRole('button', { name: /City Water/ }));
  await userEvent.click(screen.getByRole('button', { name: 'Approve' }));
  await userEvent.type(await screen.findByLabelText('Code'), '246810');
  await userEvent.click(screen.getByRole('button', { name: 'Confirm' }));
  await screen.findByRole('heading', { name: heading });
  expect(sent).toContain('sut_secret');
  expect(kept(client)).not.toContain('sut_secret');
});

it('a request still running when the customer signs out or the session ends leaves nothing once it settles', async () => {
  const client = createQueryClient();
  let answer: () => void = () => undefined;
  function Sender() {
    const m = useMutation({ mutationFn: (_: { stepUpToken: string }) => new Promise<void>((r) => (answer = r)) });
    return <button type="button" onClick={() => m.mutate({ stepUpToken: 'sut_secret' })}>Send</button>;
  }
  const view = render(<QueryClientProvider client={client}><Sender /></QueryClientProvider>);
  await userEvent.click(screen.getByRole('button', { name: 'Send' }));
  await new Promise((r) => setTimeout(r, 20));
  // Signing out and an expired session both take the signed-in screens away.
  view.unmount();
  answer();
  await new Promise((r) => setTimeout(r, 20));
  expect(client.getMutationCache().getAll()).toHaveLength(0);
});
