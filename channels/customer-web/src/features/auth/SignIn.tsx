import { useState, type FormEvent } from 'react';
import { ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { useSignIn } from '../../api/queries';
import { greetingKey, t } from '../../i18n';

export function SignIn({ expired = false, onSignedIn }: { expired?: boolean; onSignedIn?: () => void }) {
  const signIn = useSignIn();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const hasInput = username.trim() !== '' && password !== '';

  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (hasInput && !signIn.isPending) signIn.mutate({ username: username.trim(), password }, { onSuccess: () => onSignedIn?.() });
  };

  const failure = signIn.error;
  const message = failure ? (failure.problem.status === 401 ? t('signin.wrong') : t('signin.unavailable')) : expired ? t('signin.expired') : null;

  return (
    <div className="view welcome">
      <div className="topbar">
        <span className="word">
          <Icon name="mark" />
          <b>{t('app.name')}</b>
        </span>
      </div>
      <main>
        <div className="art" aria-hidden="true">
          <div className="stack">
            <div className="c1" />
            <div className="c2">
              <b>
                <Icon name="mark" />
                {t('app.name')}
              </b>
              <span>•••• •••• 0011</span>
            </div>
            <div className="badge">
              <Icon name="shield" />
            </div>
          </div>
        </div>
        <h1>{t(greetingKey(new Date().getHours()))}</h1>
        <p className="sub">{t('signin.sub')}</p>
        <form onSubmit={submit} noValidate>
          <label className="flabel" htmlFor="username">
            {t('signin.username')}
          </label>
          <div className={failure ? 'field error' : 'field'}>
            <input id="username" name="username" autoComplete="username" autoCapitalize="none" value={username} onChange={(e) => setUsername(e.target.value)} />
          </div>
          <label className="flabel" htmlFor="password">
            {t('signin.password')}
          </label>
          <div className={failure ? 'field error' : 'field'}>
            <input id="password" name="password" type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} />
          </div>
          {message ? <ErrorBanner>{message}</ErrorBanner> : null}
          <button type="submit" className="btn primary" disabled={!hasInput || signIn.isPending}>
            {signIn.isPending ? t('signin.working') : t('signin.submit')}
          </button>
        </form>
      </main>
    </div>
  );
}
