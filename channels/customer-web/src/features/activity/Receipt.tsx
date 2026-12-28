import { StaleNote } from '../../components/StaleNote';
import { useState } from 'react';
import { fetchReceiptText, useReceipt } from '../../api/activityApi';
import { useOverseasPayment } from '../../api/overseasApi';
import type { Account } from '../../api/types';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { t } from '../../i18n';
import { routeOfType } from '../overseas/logic';
import { LoadError } from './LoadError';
import { isNotSent, methodLabel, when } from './format';

/** Hands the receipt to the phone's share sheet as a file; where that is missing, saves the file. */
async function shareFile(paymentId: string): Promise<void> {
  const text = await fetchReceiptText(paymentId);
  const file = new File([text], `receipt-${paymentId}.txt`, { type: 'text/plain' });
  if (typeof navigator.canShare === 'function' && navigator.canShare({ files: [file] })) {
    try {
      await navigator.share({ files: [file] });
    } catch (e) {
      if (!(e instanceof DOMException && e.name === 'AbortError')) throw e;
    }
    return;
  }
  const url = URL.createObjectURL(file);
  const a = document.createElement('a');
  a.href = url;
  a.download = file.name;
  a.click();
  URL.revokeObjectURL(url);
}

/** Screen 14: amount, payee, date, reference, status. Shared as a file. */
export function ReceiptView({ paymentId, accounts, onBack, onDone }: { paymentId: string; accounts: Account[]; onBack: () => void; onDone: () => void }) {
  const q = useReceipt(paymentId);
  const [phase, setPhase] = useState<'idle' | 'working' | 'error'>('idle');
  const share = async () => {
    setPhase('working');
    try {
      await shareFile(paymentId);
      setPhase('idle');
    } catch {
      setPhase('error');
    }
  };
  const r = q.data;
  const route = routeOfType(r?.payment.paymentType);
  const abroad = useOverseasPayment(paymentId, route !== null);
  const payee = abroad.data?.creditor?.nameMasked ?? r?.payment.payeeName;
  // Under "It came back" the settlement date would read as the day it came back, which the bank does not give.
  const returned = r?.payment.status === 'RETURNED';
  const from = r ? accounts.find((a) => a.accountId === r.fromAccountId) : undefined;
  return (
    <div className="view">
      <AppBar title={t('receipt.title')} onBack={onBack} />
      <StaleNote of={[q, abroad]} />
      {q.isPending ? (
        <div className="content" role="status" aria-label={t('common.loading')}>
          <div className="skelrow" />
        </div>
      ) : !r ? (
        <LoadError title={t('detail.error.title')} onRetry={() => void q.refetch()} />
      ) : (
        <>
          <div className="content">
            <article className="rcpt" aria-label={t('receipt.header')}>
              <header>
                <p className="brand">
                  <Icon name="mark" />
                  {t('app.name')}
                </p>
                <p className="cap">{t('receipt.header')}</p>
                {r.payment.amount ? <MoneyDisplay money={r.payment.amount} className="disp" /> : null}
                <p className="st">
                  <Icon name={isNotSent(r.payment.status) ? 'clock' : route === 'SWIFT' ? 'plane' : 'check'} />
                  {r.payment.progress.headline}
                </p>
              </header>
              <dl>
                <div className="kv">
                  <dt>{t(payee ? 'rcpt.to' : 'rcpt.type')}</dt>
                  <dd>
                    {payee ?? methodLabel(r.payment)}
                    {payee ? <span className="sub">{methodLabel(r.payment)}</span> : null}
                  </dd>
                </div>
                {from ? (
                  <div className="kv">
                    <dt>{t('rcpt.from')}</dt>
                    <dd>
                      {from.name} ••• {from.maskedNumber}
                    </dd>
                  </div>
                ) : null}
                <div className="kv">
                  <dt>{returned ? t('detail.sent') : t('receipt.date')}</dt>
                  <dd>{when(returned ? r.payment.createdAt : (r.payment.settledAt ?? r.payment.createdAt))}</dd>
                </div>
                {r.payment.reference ? (
                  <div className="kv">
                    <dt>{t('rcpt.reference')}</dt>
                    <dd>{r.payment.reference}</dd>
                  </div>
                ) : null}
                {r.hubReference ? (
                  <div className="kv">
                    <dt>{t('receipt.bankRef')}</dt>
                    <dd>{r.hubReference}</dd>
                  </div>
                ) : null}
              </dl>
            </article>
            {phase === 'error' ? <ErrorBanner>{t('receipt.shareError')}</ErrorBanner> : null}
          </div>
          <Dock>
            <button type="button" className="btn primary" disabled={phase === 'working'} onClick={() => void share()}>
              <Icon name="share" /> {phase === 'working' ? t('receipt.sharing') : t('receipt.share')}
            </button>
            <button type="button" className="btn quiet" onClick={onDone}>
              {t('common.done')}
            </button>
          </Dock>
        </>
      )}
    </div>
  );
}
