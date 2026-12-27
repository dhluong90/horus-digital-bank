import { useBillers } from '../../api/billsApi';
import type { StandingInstruction } from '../../api/types';
import { t } from '../../i18n';

/** The payee's name on a plan: a person masked, a biller in full. Optional, so an older service that does not send it still works. */
const payeeNameOf = (p: StandingInstruction & { payeeName?: string }): string => p.payeeName?.trim() ?? '';

/** How a plan's payee is called. Without a name, a biller's code becomes its name and an account shows its last digits. */
export function usePlanName() {
  const billers = useBillers();
  return (p: StandingInstruction): string => {
    const name = payeeNameOf(p);
    if (name) return name;
    if (p.payeeLabel?.startsWith('•')) return t('up.account', { label: p.payeeLabel.replace(/^•+\s*/, '••• ') });
    return billers.data?.find((b) => b.billerCode === p.payeeLabel)?.billerName ?? p.payeeLabel ?? p.reference ?? '';
  };
}
