import { Icon } from '../../components/Icon';
import { useAuth, type SignInMessage } from '../../auth/AuthContext';
import { appConfig } from '../../config';
import { t, type MessageKey } from '../../i18n';

// Keycloak may still hold the former person's session, and then asks for that person's password. Where that can happen, say what to choose.
const MAY_SHOW_FORMER_NAME: readonly SignInMessage[] = ['expired', 'expiredTyped', 'pending', 'in', 'inTyped', 'signoutFailed'];

export function SignInScreen({ message }: { message?: SignInMessage | undefined }) {
  const { signIn, config } = useAuth();
  const tenant = (config ?? appConfig()).tenantName;
  return (
    <div className="signin">
      <div className="l">
        <div className="rings" aria-hidden="true" />
        <div className="brand" style={{ padding: 0 }}>
          <Icon name="mark" />
          <div>
            <b>{tenant}</b>
            <small>{t('brand.sub')}</small>
          </div>
        </div>
        <h1>{t('signin.headline')}</h1>
        <p>{t('signin.tagline')}</p>
      </div>
      <main className="r">
        <div className="box">
          <h2>{t('signin.title')}</h2>
          <p className="muted">{t('signin.sub', { tenant })}</p>
          {message ? (
            <div className="note stop" role="alert" data-testid="signin-message">
              <Icon name="info" size="sm" />
              <span>{t(`signin.${message}` as MessageKey)}</span>
            </div>
          ) : null}
          <button type="button" className="btn primary block" onClick={signIn} data-testid="signin">
            <Icon name="lock" size="sm" />
            {t('signin.button')}
          </button>
          {message && MAY_SHOW_FORMER_NAME.includes(message) ? (
            <p className="hint" style={{ textAlign: 'center' }} data-testid="signin-hint">
              {t('signin.restartHint')}
            </p>
          ) : null}
          <p className="hint" style={{ textAlign: 'center' }}>
            {t('signin.note')}
          </p>
        </div>
      </main>
    </div>
  );
}
