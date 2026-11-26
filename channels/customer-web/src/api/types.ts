import type { components as C } from './generated/customer-bff';
import type { components as P } from './generated/payments-bff';

export type Account = C['schemas']['Account'];
export type Home = C['schemas']['Home'];
export type PaymentRequest = P['schemas']['PaymentRequest'];
export type PaymentStatus = P['schemas']['PaymentStatus'];
export type PaymentState = P['schemas']['PaymentState'];

export function isTerminal(state: PaymentState): boolean {
  return state === 'COMPLETED' || state === 'REJECTED';
}
