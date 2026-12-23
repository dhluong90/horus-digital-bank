package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreLiens;

/**
 * Tells "not enough money" from "the money is locked" after a refusal for funds: true when the account's balance would cover the
 * amount but the balance less the active liens (Money Lock) would not. Fails closed: when the core cannot be read the answer is
 * false, so the plain insufficient-funds refusal stands.
 */
final class LockedFunds {

    private LockedFunds() {
    }

    static boolean onlyTheLockedMoneyIsShort(CoreAccounts accounts, CoreLiens liens, String tenantId, String accountId, Money amount) {
        try {
            Money balance = accounts.balance(tenantId, accountId).map(b -> b.balance()).orElse(null);
            if (balance == null || !balance.currency().equals(amount.currency()) || balance.compareTo(amount) < 0) {
                return false;
            }
            Money locked = Money.zero(amount.currency().getCurrencyCode());
            for (CoreLiens.Lien l : liens.list(tenantId, accountId)) {
                if (l.active()) {
                    locked = locked.plus(l.amount());
                }
            }
            return !locked.isZero() && balance.minus(locked).compareTo(amount) < 0;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
