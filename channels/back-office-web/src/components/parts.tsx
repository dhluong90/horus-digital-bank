import type { ReactNode } from 'react';
import { ApiError } from '../api/client';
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

/** A refused or failed call: the server's own words (RFC 9457 title and detail), plus a plain line for a 403. */
export function ProblemNote({ error, testId }: { error: unknown; testId?: string }) {
  if (!error) return null;
  const api = error instanceof ApiError ? error : null;
  const forbidden = api?.status === 403;
  return (
    <div className="note stop" role="alert" data-testid={testId ?? 'problem'}>
      <Icon name={forbidden ? 'lock' : 'warn'} />
      <div>
        <b>{api?.problem.title ?? t('state.failed')}</b>
        <div>{api?.problem.detail ?? (forbidden ? t('state.forbiddenText') : api ? '' : error instanceof Error ? error.message : '')}</div>
        {api?.code ? <small className="muted">{api.code}</small> : null}
      </div>
    </div>
  );
}

/** A list or page that could not load. A 403 reads "Blocked": the API refused the role, whatever the navigation showed. */
export function LoadError({ error }: { error: unknown }) {
  if (error instanceof ApiError && error.status === 403) {
    return (
      <div className="empty" role="alert" data-testid="blocked">
        <Icon name="lock" />
        <b>{t('state.forbidden')}</b>
        <span>{t('state.forbiddenText')}</span>
      </div>
    );
  }
  return (
    <div className="empty" role="alert">
      <Icon name="warn" />
      <b>{t('state.failed')}</b>
      <span>{error instanceof ApiError ? (error.problem.detail ?? error.message) : t('state.failedText')}</span>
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
  firstTitle?: string;
  firstSub?: string;
}

export function FourEyes({ preparedBy, second, firstTitle, firstSub }: FourEyesProps) {
  return (
    <section aria-label={t('fe.title')}>
      <div className="fe-h">
        <Icon name="shield" size="sm" />
        {t('fe.title')}
      </div>
      <ol className="fe" style={{ listStyle: 'none', marginTop: 12 }}>
        <li className={`s ${preparedBy ? 'done' : 'wait'}`}>
          <span className="d">{preparedBy ? <Icon name="check" /> : null}</span>
          <div>
            <b>{preparedBy ? t('fe.prepared', { name: preparedBy.name }) : (firstTitle ?? t('fe.youPrepare'))}</b>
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

/** Before and after. A changed row has the old value struck through and the new one on a tint, with an arrow, so colour is never the only cue. */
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
