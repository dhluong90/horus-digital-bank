import { Icon } from '../../components/Icon';
import { useAuth } from '../../auth/AuthContext';
import { appConfig } from '../../config';
import { t } from '../../i18n';

export function SignInScreen({ message }: { message?: string | undefined }) {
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
              <span>{message === 'expired' ? t('signin.expired') : message === 'expiredPending' ? t('signin.expiredPending') : message === 'ended' ? t('signin.ended') : t('signin.failed')}</span>
            </div>
          ) : null}
          <button type="button" className="btn primary block" onClick={signIn} data-testid="signin">
            <Icon name="lock" size="sm" />
            {t('signin.button')}
          </button>
          <p className="hint" style={{ textAlign: 'center' }}>
            {t('signin.note')}
          </p>
        </div>
      </main>
    </div>
  );
}
