import { useRef, useState } from 'react';
import { useSession } from '../../auth/AuthContext';
import { SCOPE } from '../../config';
import { Icon } from '../../components/Icon';
import { Panes } from '../../components/Shell';
import { Empty, Kv, LoadError, ProblemNote, Skeleton, Status } from '../../components/parts';
import { t } from '../../i18n';
import { word } from '../../labels';
import { formatMoney } from '../../money';
import { newKey } from '../../api/client';
import { navigate } from '../../router';
import { formatBusinessDate, formatClock } from '../../time';
import { useIntentKey, useMatchItems, useMatchRuns, useMissedMatchDays, useOpenMoneyCaseFromMatch, useOpenRepairFromMatch, useRunMatch, type MatchItem, type MatchRun } from '../../api/queries';
import { needsWorkOf } from '../home/useCounts';

function itemRef(i: MatchItem): string {
  return i.hubReference ?? i.endToEndId ?? i.paymentId ?? i.itemId;
}

export function MatchScreen({ runId }: { runId: string | undefined }) {
  const me = useSession();
  const canRun = me.scopes.has(SCOPE.make) || me.scopes.has(SCOPE.check);
  const runs = useMatchRuns();
  const missed = useMissedMatchDays();
  const run = runs.data?.data.find((r) => r.runId === runId) ?? (runId ? undefined : runs.data?.data[0]);
  const [everyLine, setEveryLine] = useState(false);
  const [day, setDay] = useState('');
  const runMatch = useRunMatch();
  // One request key for each day: a retry of the same day repeats its key, another day gets its own.
  const dayKeys = useRef(new Map<string, string>());
  const keyOf = (d: string) => {
    let k = dayKeys.current.get(d);
    if (!k) { k = newKey(); dayKeys.current.set(d, k); }
    return k;
  };
  const matched = (d: string) => dayKeys.current.delete(d);

  const list = (
    <>
      <div className="phead">
        <h2>{t('match.title')}</h2>
        <p>{t('match.sub')}</p>
      </div>
      {canRun ? (
        <form
          style={{ display: 'flex', gap: 8, padding: '0 20px 12px', alignItems: 'end' }}
          onSubmit={(e) => {
            e.preventDefault();
            if (!day) return;
            runMatch.mutate({ businessDate: day, key: keyOf(day) }, { onSuccess: (r) => { matched(day); navigate(`/match/${r.runId}`); } });
          }}
        >
          <div className="field" style={{ flex: 1, minWidth: 0 }}>
            <label htmlFor="match-day">{t('match.runDay')}</label>
            <input id="match-day" type="date" className="input" value={day} onChange={(e) => setDay(e.target.value)} />
          </div>
          <button type="submit" className="btn secondary" disabled={!day || runMatch.isPending} data-testid="run-match">
            {t('match.run')}
          </button>
        </form>
      ) : null}
      <ProblemNote error={runMatch.error} />
      {missed.error ? (
        <div className="note stop" role="alert" data-testid="missed-failed">
          <Icon name="warn" size="sm" />
          <span>{t('match.missedFailed')}</span>
        </div>
      ) : null}
      {missed.data?.data.map((m) => (
        <div key={m.businessDate} className="row" data-testid="missed-day">
          <b>{formatBusinessDate(m.businessDate)}</b>
          <Status tone="bad">{t('match.didNotRun')}</Status>
          <span className="sub">
            {canRun ? (
              <button
                type="button"
                className="btn ghost"
                disabled={runMatch.isPending}
                onClick={() => runMatch.mutate({ businessDate: m.businessDate, key: keyOf(m.businessDate) }, { onSuccess: (r) => { matched(m.businessDate); navigate(`/match/${r.runId}`); } })}
                data-testid="match-this-day"
              >
                {t('match.matchThisDay')}
              </button>
            ) : (
              <small>{t('match.whoCanMatch')}</small>
            )}
          </span>
        </div>
      ))}
      {runs.isLoading ? <Skeleton rows={3} /> : null}
      {runs.error ? <LoadError error={runs.error} /> : null}
      {runs.data?.data.map((r) => {
        const n = needsWorkOf(r);
        return (
          <a key={r.runId} href={`/match/${r.runId}`} className={`row${run?.runId === r.runId ? ' on' : ''}`} onClick={(e) => { e.preventDefault(); navigate(`/match/${r.runId}`); }} data-testid="run-row">
            <b>{formatBusinessDate(r.businessDate)}</b>
            <Status tone={n === 0 ? 'ok' : 'bad'}>{n === 0 ? t('match.allMatch') : t('match.toCheck', { n })}</Status>
            <span className="sub">
              <small>{t('match.orders', { n: r.ourCount.toLocaleString('en-SG') })}</small>
            </span>
          </a>
        );
      })}
    </>
  );

  if (runs.isLoading || runs.error || !run) {
    return (
      <Panes area="match" list={list} side={<div />}>
        {runs.error ? <LoadError error={runs.error} /> : runs.isLoading ? <Skeleton /> : <Empty title={t('match.noRuns')} text={t('match.noRunsText')} />}
      </Panes>
    );
  }
  return <Run key={run.runId} run={run} list={list} everyLine={everyLine} setEveryLine={setEveryLine} />;
}

function Run({ run, list, everyLine, setEveryLine }: { run: MatchRun; list: React.ReactNode; everyLine: boolean; setEveryLine: (v: boolean) => void }) {
  const me = useSession();
  const canMake = me.scopes.has(SCOPE.make);
  const readsCases = canMake || me.scopes.has(SCOPE.check);
  const items = useMatchItems(run.runId, !everyLine);
  const [pick, setPick] = useState<string | null>(null);
  const rows = items.data?.data ?? [];
  const selected = rows.find((i) => i.itemId === pick) ?? rows[0];
  const openRepair = useOpenRepairFromMatch();
  const openMoney = useOpenMoneyCaseFromMatch();
  const intent = useIntentKey();
  const n = needsWorkOf(run);

  const side = selected ? (
    <>
      <div>
        <div className="caps">{word('match.outcome', selected.outcome)}</div>
        <div className="num" style={{ fontSize: 'var(--fs-num)', fontWeight: 600, letterSpacing: '-.02em' }} data-testid="item-amount">
          {formatMoney(selected.amount)}
        </div>
        <p className="hint">{itemRef(selected)}</p>
      </div>
      <div className="diff">
        <div className="dh" style={{ gridTemplateColumns: '1fr 1fr' }}>
          <span>{t('match.weShow')}</span>
          <span>{t('match.hubShows')}</span>
        </div>
        <div className="dr" style={{ gridTemplateColumns: '1fr 1fr' }}>
          <span>{selected.ourStatus ? word('order.status', selected.ourStatus) : t('match.noOrder')}</span>
          <b>{selected.hubStatus ? word('hub.status', selected.hubStatus) : t('match.noRecord')}</b>
        </div>
      </div>
      {selected.classification ? <Kv k={t('match.class')}>{word('match.class', selected.classification)}</Kv> : null}
      {selected.detail ? <p className="hint">{selected.detail}</p> : null}
      {selected.repairCaseId && !readsCases ? (
        <Status tone="wait">{t('match.repairCaseOpen')}</Status>
      ) : selected.repairCaseId ? (
        <a className="btn primary block" href={`/repair/${selected.repairCaseId}`} onClick={(e) => { e.preventDefault(); navigate(`/repair/${encodeURIComponent(selected.repairCaseId ?? '')}`); }} data-testid="to-repair">
          <Icon name="tool" size="sm" />
          {t('match.openCase')}
        </a>
      ) : selected.moneyCaseId ? (
        <Status tone="wait">{t('match.moneyCaseOpen')}</Status>
      ) : selected.needsWork && canMake ? (
        selected.outcome === 'HUB_ONLY' ? (
          <button type="button" className="btn primary block" disabled={openMoney.isPending} onClick={() => openMoney.mutate({ itemId: selected.itemId, key: intent.key() }, { onSuccess: () => intent.done() })} data-testid="open-money-case">
            {t('match.openMoney')}
          </button>
        ) : (
          <button
            type="button"
            className="btn primary block"
            disabled={openRepair.isPending}
            onClick={() =>
              openRepair.mutate(
                { itemId: selected.itemId, key: intent.key() },
                {
                  onSuccess: (linked) => {
                    intent.done();
                    if (linked.repairCase) navigate(`/repair/${encodeURIComponent(linked.repairCase.caseId)}`);
                  },
                },
              )
            }
            data-testid="open-in-repair"
          >
            <Icon name="tool" size="sm" />
            {t('match.openRepair')}
          </button>
        )
      ) : null}
      <ProblemNote error={openRepair.error ?? openMoney.error} />
      <div className="note stop">
        <Icon name="lock" size="sm" />
        <span>{t('match.readOnly')}</span>
      </div>
    </>
  ) : (
    <div className="note">
      <Icon name="check" size="sm" />
      <span>{t('match.nothingSelected')}</span>
    </div>
  );

  return (
    <Panes area="match" detail={formatBusinessDate(run.businessDate)} list={list} side={side}>
      <div className="mh">
        <h1>{formatBusinessDate(run.businessDate)}</h1>
        <p>{run.generatedAt ? t('match.report', { time: formatClock(run.generatedAt) }) : t('match.reportPending')}</p>
      </div>
      <div className="stats" style={{ marginBottom: 16 }}>
        <div className="card stat">
          <div className="n">{run.matched.toLocaleString('en-SG')}</div>
          <div className="l">{t('match.matched')}</div>
        </div>
        <div className="card stat">
          <div className="n">{run.mismatched.toLocaleString('en-SG')}</div>
          <div className="l">{t('match.differs')}</div>
        </div>
        <div className="card stat">
          <div className="n">{(run.hubOnly + run.oursOnlyExceptions).toLocaleString('en-SG')}</div>
          <div className="l">{t('match.oneSide')}</div>
        </div>
      </div>
      <div className="card pad" style={{ marginBottom: 16 }} data-testid="settled-line">
        <Status tone={run.settledAgrees ? 'ok' : 'bad'}>{t(run.settledAgrees ? 'match.settledAgrees' : 'match.settledDiffers')}</Status>
        <p className="hint">{t('match.settledNote')}</p>
      </div>
      <div className="card">
        <div className="ch">
          <h2>{t(everyLine ? 'match.allLines' : 'match.needWork', { n })}</h2>
          <button type="button" className="btn ghost" onClick={() => setEveryLine(!everyLine)} data-testid="toggle-lines">
            {t(everyLine ? 'match.showWork' : 'match.showAll')}
          </button>
        </div>
        {items.isLoading ? <Skeleton rows={3} /> : null}
        {items.error ? <LoadError error={items.error} /> : null}
        {items.data && rows.length === 0 ? <Empty title={t('match.cleanTitle')} text={t('match.cleanText')} /> : null}
        {rows.length > 0 ? (
          <table className="t">
            <thead>
              <tr>
                <th>{t('match.colPayment')}</th>
                <th>{t('match.weShow')}</th>
                <th>{t('match.hubShows')}</th>
                <th className="r">{t('match.colAmount')}</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((i) => (
                <tr key={i.itemId} className={`click${selected?.itemId === i.itemId ? ' on' : ''}`} onClick={() => setPick(i.itemId)} data-testid="match-row">
                  <td className="ref">
                    <button type="button" onClick={() => setPick(i.itemId)} style={{ font: 'inherit', fontWeight: 600 }}>
                      {itemRef(i)}
                    </button>
                    <small>{word('match.outcome', i.outcome)}</small>
                  </td>
                  <td>{i.ourStatus ? word('order.status', i.ourStatus) : t('match.noOrder')}</td>
                  <td>{i.hubStatus ? word('hub.status', i.hubStatus) : t('match.noRecord')}</td>
                  <td className="r num">
                    <b>{formatMoney(i.amount)}</b>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        ) : null}
      </div>
    </Panes>
  );
}
