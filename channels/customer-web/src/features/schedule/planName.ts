import { useBillers } from '../../api/billsApi';
import type { StandingInstruction } from '../../api/types';
import { t } from '../../i18n';

/** How a plan's payee is called: a person masked, a biller in full. Without a name, a biller's code becomes its name and an account shows its last digits. */
export function usePlanName() {
  const billers = useBillers();
  return (p: StandingInstruction): string => {
    const name = p.payeeName?.trim();
    if (name) return name;
    if (p.payeeLabel?.startsWith('•')) return t('up.account', { label: p.payeeLabel.replace(/^•+\s*/, '••• ') });
    return billers.data?.find((b) => b.billerCode === p.payeeLabel)?.billerName ?? p.payeeLabel ?? p.reference ?? '';
  };
}

/** The last digits of a plan's account, for the line under a name the bank gave. Without a name the digits are already the title. */
export function planTail(p: StandingInstruction): string {
  return p.payeeName?.trim() && p.payeeLabel?.startsWith('•') ? p.payeeLabel.replace(/^•+\s*/, '••• ') : '';
}
