import { useEffect, useState } from 'react';
import type { Account } from '../../api/types';
import type { AgainForm } from '../confirm/again';
import { openOrder, type OpenOrder } from './openOrder';

/** Looks once for an open order of this customer. Undefined until it has looked: nothing may be paid before that. */
export function useOpenOrder(form: AgainForm, accounts: ReadonlyArray<Account>): OpenOrder | null | undefined {
  const [order, setOrder] = useState<OpenOrder | null>();
  const known = accounts.length > 0;
  useEffect(() => {
    // Without the accounts the customer's own note would pass for another's.
    if (!known) return undefined;
    let gone = false;
    // Whose a note is cannot be told: it is not shown as this customer's, and the look before an order goes out stops that order.
    void openOrder(form, accounts)
      .catch(() => null)
      .then((o) => {
        if (!gone) setOrder(o);
      });
    return () => {
      gone = true;
    };
    // The accounts are read again now and then; whose they are does not change while this is open.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [form, known]);
  return order;
}
