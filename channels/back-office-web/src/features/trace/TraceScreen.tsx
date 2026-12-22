import { useState } from 'react';
import { Link } from '../../components/Link';
import { Panes } from '../../components/Shell';
import { Empty, Kv, LoadError, Skeleton, Status } from '../../components/parts';
import { t, type MessageKey } from '../../i18n';
import { useSession } from '../../auth/AuthContext';
import { SCOPE } from '../../config';
import { maskPerson, orderTone, word } from '../../labels';
import { formatMoney } from '../../money';
import { formatClock, formatDayLong } from '../../time';
import { useTrace } from '../../api/queries';
import { countByKind, detailRows, KINDS, ruleVersion, type Step, type StepKind } from './traceModel';

/** One payment, every step in time order, with the rule set and version behind each rule decision. */
export function TraceScreen({ paymentId }: { paymentId: string }) {
  const trace = useTrace(paymentId);
  const me = useSession();
  const shownName = (name: string) => (me.scopes.has(SCOPE.check) ? name : maskPerson(name));
  const [filter, setFilter] = useState<StepKind | 'ALL'>('ALL');
  const [pick, setPick] = useState<number | null>(null);
  const steps = trace.data?.steps ?? [];
  const counts = countByKind(steps);
  const shown = steps.map((s, i) => ({ s, i })).filter(({ s }) => filter === 'ALL' || s.kind === filter);
  const firstRule = shown.find(({ s }) => s.kind === 'RULE')?.i;
  const selectedIndex = pick ?? firstRule ?? shown[0]?.i;
  const selected: Step | undefined = selectedIndex === undefined ? undefined : steps[selectedIndex];

  const list = (
    <>
      <div className="phead">
        <h2>{t('trace.title')}</h2>
        <p>{t('trace.sub')}</p>
      </div>
      {trace.data ? (
        <div style={{ padding: '0 20px 12px' }}>
          <div className="caps">{t('trace.payment')}</div>
          <div className="num" style={{ fontSize: 'var(--fs-h1)', fontWeight: 600, letterSpacing: '-.015em' }} data-testid="trace-amount">
            {formatMoney({ currency: trace.data.currency, amountMinor: trace.data.amountMinor })}
          </div>
          <Status tone={orderTone(trace.data.status)}>{word('order.status', trace.data.status)}</Status>
        </div>
      ) : null}
      <div className="group-h caps">{t('trace.show')}</div>
      {(['ALL', ...KINDS] as const).map((k) => (
        <button key={k} type="button" className={`row${filter === k ? ' on' : ''}`} aria-pressed={filter === k} onClick={() => { setFilter(k); setPick(null); }} data-testid={`filter-${k}`}>
          <b>{t(`trace.kind.${k}` as MessageKey)}</b>
          <span className="a">{k === 'ALL' ? steps.length : counts[k]}</span>
        </button>
      ))}
    </>
  );

  const side = selected ? <StepDetail step={selected} paymentId={paymentId} shownName={shownName} /> : <div />;
  let lastDay = '';
  return (
    <Panes area="search" detail={trace.data?.hubReference ?? paymentId} list={list} side={side}>
      <div className="mh">
        <h1>{trace.data?.hubReference ?? paymentId}</h1>
        <p>{t('trace.mid')}</p>
      </div>
      {trace.isLoading ? <Skeleton rows={6} /> : null}
      {trace.error ? <LoadError error={trace.error} /> : null}
      {trace.data && steps.length === 0 ? <Empty title={t('trace.none')} /> : null}
      {shown.length > 0 ? (
        <div className="card">
          <div className="tl">
            {shown.map(({ s, i }) => {
              const day = formatDayLong(s.at);
              const header = day !== lastDay ? <div key={`d-${i}`} className="dayline">{day}</div> : null;
              lastDay = day;
              return (
                <div key={i}>
                  {header}
                  <button type="button" className={`ev${selectedIndex === i ? ' on' : ''}`} aria-pressed={selectedIndex === i} onClick={() => setPick(i)} data-testid="step" data-kind={s.kind}>
                    <span className="tm">{formatClock(s.at)}</span>
                    <span>
                      <span className="kind">{t(`trace.kind.${s.kind}` as MessageKey)}</span>
                      <b>{s.title}</b>
                      <small>{[s.actor ? shownName(s.actor) : undefined, detailRows(s).find((r) => r.label === 'Summary')?.value].filter(Boolean).join(' · ')}</small>
                    </span>
                  </button>
                </div>
              );
            })}
          </div>
        </div>
      ) : null}
    </Panes>
  );
}

function StepDetail({ step, paymentId, shownName }: { step: Step; paymentId: string; shownName: (name: string) => string }) {
  const rule = ruleVersion(step);
  const rows = detailRows(step);
  return (
    <>
      <div>
        <div className="caps">{t(`trace.kind.${step.kind}` as MessageKey)}</div>
        <h2 className="sh" data-testid="step-title">
          {step.title}
        </h2>
      </div>
      {rule ? (
        <div className="decided" data-testid="rule-version">
          <div className="caps">{t('trace.decidedBy')}</div>
          <div style={{ fontWeight: 700, fontSize: 'var(--fs-h2)' }}>{rule.ruleSet}</div>
          <div style={{ fontSize: 'var(--fs-h1)', fontWeight: 600, letterSpacing: '-.015em', lineHeight: 1.2 }}>{t('trace.version', { n: rule.version })}</div>
          {rule.published ? <small className="muted">{t('trace.published', { date: rule.published })}</small> : null}
        </div>
      ) : null}
      <div>
        {rows.map((r) => (
          <Kv key={r.label} k={r.label}>
            {r.value}
          </Kv>
        ))}
        {step.actor ? <Kv k={t('trace.actor')}>{shownName(step.actor)}</Kv> : null}
      </div>
      <div style={{ marginTop: 'auto' }}>
        <Link to={`/evidence/${encodeURIComponent(paymentId)}`} className="btn primary block" data-testid="export-evidence">
          {t('trace.export')}
        </Link>
        <p className="hint" style={{ marginTop: 8 }}>
          {t('trace.exportHint')}
        </p>
      </div>
    </>
  );
}
