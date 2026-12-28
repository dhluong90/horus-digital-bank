import type { OverseasCreditorView } from '../../api/overseasApi';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay, MoneyInline } from '../../components/Money';
import { t } from '../../i18n';
import type { Money } from '../../money';
import { Row } from '../payacct/Sent';

/**
 * The beneficiary as the bank holds it, masked by the process. This is the only view of the beneficiary the app has after
 * the details were sent: no clear name, no clear account, nothing to copy. What the customer confirms here is what is signed.
 */
export function ConfirmBeneficiary({ view, debit, changed, afterCheck = false, onConfirm, onCancel }: { view: OverseasCreditorView; debit: Money; changed: boolean; afterCheck?: boolean; onConfirm: () => void; onCancel: () => void }) {
  return (
    <div className="view">
      <AppBar title={t('os.confirm.title')} onBack={onCancel} />
      <div className="content">
        <p className="pagesub" style={{ marginTop: 8 }}>
          {t(afterCheck ? 'os.confirm.found' : 'os.confirm.line')}
        </p>
        {changed ? (
          <p className="banner" role="alert">
            <Icon name="info" />
            <span>{t('os.confirm.changed')}</span>
          </p>
        ) : null}
        <div className="caps">{t('os.confirm.gets')}</div>
        {view.creditAmount ? <MoneyDisplay money={view.creditAmount} className="big disp" /> : null}
        <dl className="panelcard oc-body maskedview" aria-label={t('os.confirm.title')} style={{ padding: '4px 16px', marginTop: 16 }}>
          {view.nameMasked ? <Row k={t('os.confirm.name')} v={view.nameMasked} /> : null}
          {view.accountMasked ? <Row k={t('os.confirm.account')} v={view.accountMasked} /> : null}
          {view.bank ? <Row k={t('os.confirm.bank')} v={view.bank} /> : null}
          {view.country ? <Row k={t('os.confirm.country')} v={view.country} /> : null}
          <div className="kv">
            <dt>{t('os.confirm.youPay')}</dt>
            <dd>
              <MoneyInline money={debit} />
            </dd>
          </div>
        </dl>
        <p className="hint">{t('os.confirm.partial')}</p>
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={onConfirm}>
          {t('os.confirm.button')}
        </button>
        <button type="button" className="btn quiet" onClick={onCancel}>
          {t('os.confirm.cancel')}
        </button>
      </Dock>
    </div>
  );
}
