import { useEffect, useRef, type ReactNode } from 'react';
import { ApiError } from '../api/client';
import { problemWords } from '../api/problem';
import { t } from '../i18n';
import type { Tone } from '../labels';
import { Icon } from './Icon';

/** Status is a dot and words, never a filled badge. */
export type { Tone };
export function Status({ tone, children }: { tone: Tone; children: ReactNode }) {
  return (
    <span className={`st ${tone}`}>
      <i aria-hidden="true" />
      {children}
    </span>
  );
}

export function Skeleton({ rows = 4 }: { rows?: number }) {
  return (
    <div className="card pad" aria-busy="true" aria-label={t('state.loading')} style={{ display: 'grid', gap: 14 }}>
      {Array.from({ length: rows }, (_, i) => (
        <span key={i} className="sk" style={{ width: `${90 - i * 12}%` }} />
      ))}
    </div>
  );
}

export function Empty({ title, text }: { title: string; text?: string }) {
  return (
    <div className="empty">
      <Icon name="check" />
      <b>{title}</b>
      {text ? <span>{text}</span> : null}
    </div>
  );
}

/** A refused or failed call, in plain words (see problemWords). The server's validator text is never shown. */
export function ProblemNote({ error, testId }: { error: unknown; testId?: string }) {
  if (!error) return null;
  const words = problemWords(error);
  return (
    <div className="note stop" role="alert" data-testid={testId ?? 'problem'}>
      <Icon name={words.forbidden ? 'lock' : 'warn'} />
      <div>
        <b>{words.title}</b>
        <div>{words.text}</div>
      </div>
    </div>
  );
}

/** An area the person's role does not open. */
export function Blocked() {
  return (
    <div className="empty" role="alert" data-testid="blocked">
      <Icon name="lock" />
      <b>{t('state.forbidden')}</b>
      <span>{t('state.forbiddenText')}</span>
    </div>
  );
}

/** A list or page that could not load. A 403 reads "No access": the API refused the role, whatever the navigation showed. */
export function LoadError({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  const words = problemWords(error);
  if (words.forbidden) return <Blocked />;
  return (
    <div className="empty" role="alert">
      <Icon name="warn" />
      <b>{t('state.failed')}</b>
      <span>{error instanceof ApiError ? words.text : t('state.failedText')}</span>
      {onRetry ? (
        <button type="button" className="btn secondary" onClick={onRetry} data-testid="try-again">
          {t('action.tryAgain')}
        </button>
      ) : null}
    </div>
  );
}

export function Kv({ k, children }: { k: string; children: ReactNode }) {
  return (
    <div className="kv">
      <span className="k">{k}</span>
      <span className="v">{children}</span>
    </div>
  );
}

/** "Two people are needed": who prepared and who decides. */
export interface FourEyesProps {
  preparedBy?: { name: string; when: string } | undefined;
  /** What the second person's step says: waiting, done or rejected. */
  second: { state: 'wait' | 'done' | 'bad'; title: string; sub: string };
  /** The request is over, so nobody is needed any more. */
  ended?: boolean;
  firstTitle?: string;
  firstSub?: string;
  /** The title of a first person who has acted, when "prepared" is the wrong verb (a block is asked for). */
  preparedTitle?: string;
}

export function FourEyes({ preparedBy, second, ended, firstTitle, firstSub, preparedTitle }: FourEyesProps) {
  const title = t(ended ? 'fe.ended' : 'fe.title');
  return (
    <section aria-label={title}>
      <div className="fe-h">
        <Icon name="shield" size="sm" />
        {title}
      </div>
      <ol className="fe" style={{ listStyle: 'none', marginTop: 12 }}>
        <li className={`s ${preparedBy ? 'done' : 'wait'}`}>
          <span className="d">{preparedBy ? <Icon name="check" /> : null}</span>
          <div>
            <b>{preparedBy ? (preparedTitle ?? t('fe.prepared', { name: preparedBy.name })) : (firstTitle ?? t('fe.youPrepare'))}</b>
            <span className="t">{preparedBy ? preparedBy.when : (firstSub ?? t('fe.now'))}</span>
          </div>
        </li>
        <li className={`s ${second.state}`}>
          <span className="d">{second.state === 'done' ? <Icon name="check" /> : second.state === 'bad' ? <Icon name="x" /> : null}</span>
          <div>
            <b>{second.title}</b>
            <span className="t">{second.sub}</span>
          </div>
        </li>
      </ol>
    </section>
  );
}

export interface DiffRowData {
  label: string;
  before: string;
  after: string;
}

/** Before and after. A changed row has the old value struck through and the new one in bold forest green, with an arrow, so colour is never the only cue. */
export function Diff({ rows }: { rows: readonly DiffRowData[] }) {
  return (
    <div className="diff" role="table" aria-label={t('diff.title')} data-testid="diff">
      <div className="dh" role="row">
        <span role="columnheader">{t('diff.item')}</span>
        <span role="columnheader">{t('diff.before')}</span>
        <span />
        <span role="columnheader">{t('diff.after')}</span>
      </div>
      {rows.map((r) => {
        const same = r.before === r.after;
        return (
          <div key={r.label} className={`dr${same ? ' same' : ''}`} role="row">
            <span className="k" role="cell">
              {r.label}
            </span>
            <span className="o" role="cell">
              {r.before}
            </span>
            <span className="ar" aria-hidden="true">
              <Icon name="arrow" size="sm" />
            </span>
            <span className="n" role="cell">
              {r.after}
            </span>
          </div>
        );
      })}
    </div>
  );
}

/** A page title that takes focus when it appears: after a decision the screen has moved on, and a keyboard or screen-reader user starts at the top. */
export function FocusTitle({ children }: { children: ReactNode }) {
  const ref = useRef<HTMLHeadingElement>(null);
  useEffect(() => ref.current?.focus(), []);
  return (
    <h1 ref={ref} tabIndex={-1}>
      {children}
    </h1>
  );
}
