import { t } from '../../i18n';

/** Every refusal says first that nothing was sent: an amber dot and plain text, no box. */
export function NothingSent() {
  return (
    <p className="notmoved">
      <span className="dot" aria-hidden="true" />
      {t('reject.kicker')}
    </p>
  );
}
