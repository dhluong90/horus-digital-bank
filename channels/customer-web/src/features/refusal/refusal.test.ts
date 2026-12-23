import { describe, expect, it } from 'vitest';
import { PAY_ROUTES, refusalFor, type PayRoute, type RefusalAction, type RefusalPlan } from './refusal';

const open = { amountEditable: true, canOpenMoneyLock: true };
const pick = (p: RefusalPlan) => ({ kind: p.kind, wording: p.wording, actions: p.actions });

describe.each(PAY_ROUTES)('the refusal mapping on the %s route', (route: PayRoute) => {
  it('paused (PAYMENT_BLOCKED) offers only the way home', () => {
    expect(pick(refusalFor('PAYMENT_BLOCKED', route, open))).toEqual({ kind: 'plain', wording: 'PAYMENT_BLOCKED', actions: ['home'] });
  });

  it('FUNDS_LOCKED shows the locked screen with Change amount and Open Money Lock', () => {
    expect(pick(refusalFor('FUNDS_LOCKED', route, open))).toEqual({ kind: 'locked', wording: 'FUNDS_LOCKED', actions: ['change', 'moneyLock'] });
  });

  it('FUNDS_LOCKED stays the locked screen when the route has no way to Money Lock', () => {
    expect(pick(refusalFor('FUNDS_LOCKED', route, { ...open, canOpenMoneyLock: false }))).toEqual({ kind: 'locked', wording: 'FUNDS_LOCKED', actions: ['change', 'home'] });
  });

  it('PER_PAYMENT_LIMIT_EXCEEDED names the limit for one payment and the amount asked', () => {
    const p = refusalFor('PER_PAYMENT_LIMIT_EXCEEDED', route, open);
    expect(pick(p)).toEqual({ kind: 'plain', wording: 'PER_PAYMENT_LIMIT_EXCEEDED', actions: ['change', 'home'] });
    expect(p.namesAmount).toBe(true);
  });

  it('LIMIT_EXCEEDED shows the daily limit, with sending what is left first', () => {
    expect(pick(refusalFor('LIMIT_EXCEEDED', route, open))).toEqual({ kind: 'dailyLimit', wording: 'LIMIT_EXCEEDED', actions: ['sendLeft', 'change', 'home'] });
  });

  it('NEW_PAYEE_CAP_EXCEEDED names the new payee limit', () => {
    expect(pick(refusalFor('NEW_PAYEE_CAP_EXCEEDED', route, open))).toEqual({ kind: 'plain', wording: 'NEW_PAYEE_CAP_EXCEEDED', actions: ['change', 'home'] });
  });

  it('INSUFFICIENT_FUNDS offers a new amount, then home', () => {
    expect(pick(refusalFor('INSUFFICIENT_FUNDS', route, open))).toEqual({ kind: 'plain', wording: 'INSUFFICIENT_FUNDS', actions: ['change', 'home'] });
  });

  it('COOLING_OFF_ACTIVE gives the opening time and Done only', () => {
    expect(pick(refusalFor('COOLING_OFF_ACTIVE', route, open))).toEqual({ kind: 'coolingOff', wording: 'default', actions: ['done'] });
  });

  it('an unknown code and no code get the default wording, a new amount, then home', () => {
    for (const code of ['SOMETHING_NEW', null]) {
      expect(pick(refusalFor(code, route, open))).toEqual({ kind: 'plain', wording: 'default', actions: ['change', 'home'] });
    }
  });

  it('every plan has a next step and never more than one primary', () => {
    const codes = ['PAYMENT_BLOCKED', 'FUNDS_LOCKED', 'LIMIT_EXCEEDED', 'PER_PAYMENT_LIMIT_EXCEEDED', 'HUB_REJECTED', 'NAME_MISMATCH', 'QR_EXPIRED', 'HOLD_CANCELLED', 'DUPLICATE_DECLINED', 'X', null];
    for (const code of codes) {
      const { actions } = refusalFor(code, route, open);
      expect(actions.length).toBeGreaterThan(0);
      expect(new Set(actions).size).toBe(actions.length);
    }
  });
});

describe('route-specific refusals', () => {
  const actionsOf = (code: string, route: PayRoute): readonly RefusalAction[] => refusalFor(code, route, open).actions;

  it('NAME_MISMATCH shows the typed name on the account route and asks for a fresh check on PayNow and QR', () => {
    expect(refusalFor('NAME_MISMATCH', 'account', open)).toMatchObject({ wording: 'NAME_MISMATCH', showsEnteredName: true, actions: ['again', 'home'] });
    for (const route of ['paynow', 'qr'] as const) expect(refusalFor('NAME_MISMATCH', route, open)).toMatchObject({ wording: 'CHECK_AGAIN', showsEnteredName: false, actions: ['checkAgain', 'home'] });
    for (const route of ['transfer', 'bill'] as const) expect(refusalFor('NAME_MISMATCH', route, open).wording).toBe('default');
  });

  it('QR codes are worded only where a QR or PayNow payment can raise them', () => {
    expect(refusalFor('QR_EXPIRED', 'qr', open)).toMatchObject({ wording: 'QR_EXPIRED', actions: ['scanAgain', 'home'] });
    expect(refusalFor('QR_EXPIRED', 'transfer', open).wording).toBe('default');
  });

  it('a QR that fixes the amount offers Scan again instead of Change amount, and no smaller amount', () => {
    const fixed = { ...open, amountEditable: false };
    expect(refusalFor('FUNDS_LOCKED', 'qr', fixed).actions).toEqual(['scanAgain', 'moneyLock']);
    expect(refusalFor('LIMIT_EXCEEDED', 'qr', fixed).actions).toEqual(['scanAgain', 'home']);
    expect(refusalFor('PAYMENT_BLOCKED', 'qr', fixed).actions).toEqual(['home']);
  });

  it('a held payment that was cancelled offers Pay again only; a declined repeat offers Done only', () => {
    expect(actionsOf('HOLD_CANCELLED', 'account')).toEqual(['payAgain']);
    expect(actionsOf('DUPLICATE_DECLINED', 'paynow')).toEqual(['done']);
  });
});
