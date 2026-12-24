import { useState, type FormEvent } from 'react';
import { ErrorBanner } from '../../components/Chrome';
import { HarbourScene } from '../../components/Harbour';
import { Icon } from '../../components/Icon';
import { ApiError } from '../../api/client';
import { useSignIn } from '../../api/queries';
import { greetingKey, t } from '../../i18n';
import { now, wallClock } from '../../clock';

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
  const message = failure ? (failure instanceof ApiError && failure.problem.status === 401 ? t('signin.wrong') : t('signin.unavailable')) : expired ? t('signin.expired') : null;

  return (
    <div className="view signin">
      <HarbourScene className="scene" viewBox="0 -150 390 560" />
      <div className="brand">
        <Icon name="mark" />
        {t('app.name')}
      </div>
      <h1 className="hello">
        <span className="k">{t('signin.greeting', { greeting: t(greetingKey(wallClock(now()).hour)) })}</span>
        <span className="n">{t('signin.hello')}</span>
      </h1>
      <form className="signsheet" onSubmit={submit} noValidate>
        <label className="flabel" htmlFor="username">
          {t('signin.username')}
        </label>
        <input
          id="username"
          name="username"
          className={failure ? 'input error' : 'input'}
          autoComplete="username"
          autoCapitalize="none"
          spellCheck={false}
          value={username}
          onChange={(e) => setUsername(e.target.value)}
        />
        <label className="flabel" htmlFor="password">
          {t('signin.password')}
        </label>
        <input
          id="password"
          name="password"
          type="password"
          className={failure ? 'input secret error' : 'input secret'}
          autoComplete="current-password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
        />
        {message ? <ErrorBanner>{message}</ErrorBanner> : null}
        <button type="submit" className="btn primary" disabled={!hasInput || signIn.isPending}>
          {signIn.isPending ? t('signin.working') : t('signin.submit')}
        </button>
      </form>
    </div>
  );
}
