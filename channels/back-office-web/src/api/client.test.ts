import { afterEach, describe, expect, it, vi } from 'vitest';
import { api, configureApi, dropApi, SESSION_EXPIRED, sessionEvents } from './client';

afterEach(() => {
  dropApi();
  vi.unstubAllGlobals();
});

describe('the API client and the end of a session', () => {
  it('a 401 names the token that was refused, so a late answer for an earlier sign-in can be told apart', async () => {
    vi.stubGlobal('fetch', async () => new Response('{"status":401}', { status: 401, headers: { 'Content-Type': 'application/problem+json' } }));
    let token = 'first-token';
    configureApi('http://api.test', () => token);
    const seen: string[] = [];
    const on = (e: Event) => seen.push((e as CustomEvent<string>).detail);
    sessionEvents.addEventListener(SESSION_EXPIRED, on);
    await api().GET('/api/v1/payment-blocks', {});
    token = 'second-token';
    await api().GET('/api/v1/payment-blocks', {});
    sessionEvents.removeEventListener(SESSION_EXPIRED, on);
    expect(seen).toEqual(['first-token', 'second-token']);
  });

  it('after the client is dropped no call can be made until the next sign-in', () => {
    configureApi('http://api.test', () => 't');
    dropApi();
    expect(() => api()).toThrow('sign in first');
  });
});
