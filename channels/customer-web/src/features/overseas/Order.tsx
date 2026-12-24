import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { fetchPayment, useRefreshBalances } from '../../api/queries';
import { usePaymentOutcome } from '../../api/usePaymentOutcome';
import type { OverseasCreditorView } from '../../api/overseasApi';
import { Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { NoticeView } from '../../components/NoticeView';
import { t } from '../../i18n';
import { formatMoney, type Money } from '../../money';
import { ConfirmItsYou, deliverToPayment } from '../stepup/ConfirmItsYou';
import { ConfirmBeneficiary } from './Confirm';
import { isOverseas, type RouteKind } from './logic';

interface Props {
  paymentId: string;
  route: RouteKind;
  debit: Money;
  onNewRate: () => void;
  onTrack: (masked: string, gets: Money | null) => void;
  onExit: () => void;
}

/** One order after it was placed: show the masked beneficiary, sign what was shown, then say where the money is. */
export function Order({ paymentId, route, debit, onNewRate, onTrack, onExit }: Props) {
  const { status } = usePaymentOutcome(paymentId);
  const refresh = useRefreshBalances();
  const state = status?.status;
  // The masked view comes from the read of the payment; a pushed update does not carry it.
  const read = useQuery({
    queryKey: ['overseas', 'order', paymentId],
    enabled: state === 'PENDING_AUTH',
    gcTime: 0,
    staleTime: 0,
    queryFn: async () => (await fetchPayment(paymentId)).payment,
  });
  const view: OverseasCreditorView | undefined = isOverseas(read.data) ? read.data?.creditor : undefined;
  const [signing, setSigning] = useState<{ caseVersion: string } | null>(null);
  const [changed, setChanged] = useState(false);
  const [confirmed, setConfirmed] = useState(false);
  const [maskedName, setMaskedName] = useState('');
  const [gets, setGets] = useState<Money | null>(null);

  useEffect(() => {
    if (state === 'COMPLETED') void refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state]);

  if (state === 'REJECTED') {
    // The words are the bank's own, as given.
    return (
      <NoticeView
        title={t('os.rejected.title')}
        body={status?.reasonMessage ?? t('os.rejected.default')}
        tone="wait"
        primary={{ label: t('os.rejected.again'), onClick: onNewRate }}
        secondary={{ label: t('reject.close'), onClick: onExit }}
      />
    );
  }

  if (state === 'PENDING_AUTH' && !confirmed) {
    if (!view || read.isFetching) {
      return (
        <div className="view">
          <div className="proc" role="status" aria-live="polite">
            <h2>{t('os.confirm.loading')}</h2>
          </div>
        </div>
      );
    }
    if (signing) {
      return (
        <ConfirmItsYou
          action="PAYMENT_ORDER_SIGN"
          binding={{ paymentId, caseVersion: signing.caseVersion }}
          signing={{ amount: debit, to: view.nameMasked ?? '', ...(view.accountMasked ? { account: view.accountMasked } : {}) }}
          doing="payment"
          onToken={async (token, key, left) => {
            await deliverToPayment(paymentId, token, key, left);
            setConfirmed(true);
          }}
          onCaseChanged={() => {
            // What was shown is no longer what is held: read it again and ask again.
            setSigning(null);
            setChanged(true);
            void read.refetch();
          }}
          onCancel={() => setSigning(null)}
        />
      );
    }
    return (
      <ConfirmBeneficiary
        view={view}
        debit={debit}
        changed={changed}
        onConfirm={() => {
          setMaskedName(view.nameMasked ?? '');
          setGets(view.creditAmount ?? null);
          setSigning({ caseVersion: view.caseVersion });
        }}
        onCancel={onExit}
      />
    );
  }

  if (state === 'COMPLETED') {
    const arrived = route === 'PAYNOW_XB';
    const name = maskedName || view?.nameMasked || '';
    return (
      <div className="view">
        <div className="content">
          <div className="oc">
            <div className="terminus">
              <Icon name={arrived ? 'check' : 'plane'} />
            </div>
            <div className="caps accent">{arrived ? t('os.arrived.title') : t('os.sent.title')}</div>
            {gets ? <MoneyDisplay money={gets} className="amt disp" /> : <MoneyDisplay money={debit} className="amt disp" />}
            <div className="to">{arrived && gets ? t('os.arrived.line', { amount: formatMoney(gets), name }) : t('os.sent.line')}</div>
          </div>
        </div>
        <Dock>
          <button type="button" className="btn primary" onClick={() => onTrack(name, gets)}>
            {t('os.sent.track')}
          </button>
          <button type="button" className="btn quiet" onClick={onExit}>
            {t('receipt.done')}
          </button>
        </Dock>
      </div>
    );
  }

  return (
    <div className="view">
      <div className="proc" role="status" aria-live="polite">
        <div className="caps accent">{t('transfer.sendingKicker')}</div>
        <h2>{t('os.sending')}</h2>
      </div>
    </div>
  );
}
