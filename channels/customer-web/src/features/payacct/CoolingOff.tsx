import { useQuery } from '@tanstack/react-query';
import { fetchPayment } from '../../api/queries';
import { NoticeView } from '../../components/NoticeView';
import { formatInstant } from '../../clock';
import { t } from '../../i18n';

/** The reason code of a payment refused while a new device is in its cooling-off (payments-bff contract). */
export const COOLING_OFF_ACTIVE = 'COOLING_OFF_ACTIVE';

/**
 * "We could not send this yet" (screen 12b). It says nothing was sent and gives the one time payments open again, as the server
 * returns it on the read of the payment. It never shows a limit, a reason or a smaller amount to try, and offers Done only.
 */
export function CoolingOff({ paymentId, onDone }: { paymentId: string; onDone: () => void }) {
  const read = useQuery({ queryKey: ['payment', paymentId, 'opens-at'], gcTime: 0, queryFn: () => fetchPayment(paymentId).then((r) => r.payment.opensAt ?? null) });
  const at = read.data ? formatInstant(read.data) : null;
  return (
    <NoticeView
      title={t('cool.title')}
      body={at ? t('cool.body', { at }) : t('cool.bodyNoTime')}
      tone="wait"
      icon="clock"
      primary={{ label: t('common.done'), onClick: onDone }}
    />
  );
}
