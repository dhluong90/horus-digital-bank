import { useSession } from '../../auth/AuthContext';
import { opensArea } from '../../auth/token';
import { appConfig, SCOPE } from '../../config';
import { Icon } from '../../components/Icon';
import { Link } from '../../components/Link';
import { Panes } from '../../components/Shell';
import { Empty, Skeleton, Status } from '../../components/parts';
import { t } from '../../i18n';
import { word } from '../../labels';
import { formatMoney } from '../../money';
import { formatBusinessDate, formatDuration } from '../../time';
import { useRepairCases } from '../../api/queries';
import { useQueueCounts } from './useCounts';

function firstName(name: string): string {
  return name.split(/\s+/)[0] ?? name;
}

function greetingKey(hour: number) {
  return hour < 12 ? 'home.morning' : hour < 18 ? 'home.afternoon' : 'home.evening';
}

/** Home follows the role: a maker sees the oldest repairs, a checker what waits for a second person, a viewer the match and a way to search. */
export function HomeScreen() {
  const me = useSession();
  const counts = useQueueCounts();
  const ops = me.scopes.has(SCOPE.make) || me.scopes.has(SCOPE.check);
  const approves = opensArea(me, 'approvals');
  const oldest = useRepairCases('OPEN', ops);
  const hour = Number(new Intl.DateTimeFormat('en-GB', { hour: 'numeric', hour12: false, timeZone: appConfig().timeZone }).format(new Date()));
  const queue = (to: string, title: string, sub: string, n: number | undefined) => (
    <Link to={to} className="row" key={to}>
      <b>{title}</b>
      <span className="a" style={{ fontSize: 'var(--fs-h2)' }}>
        {n ?? '—'}
      </span>
      <span className="sub">
        <small>{sub}</small>
        <Icon name="chev" size="sm" />
      </span>
    </Link>
  );
  const list = (
    <>
      <div className="phead">
        <h2>{t('home.queues')}</h2>
        <p>{t('home.queuesSub')}</p>
      </div>
      {ops ? queue('/repair', t('nav.repair'), t('home.repairSub'), counts.repair) : null}
      {approves ? queue('/approvals', t('nav.approvals'), t('home.approvalsSub'), counts.approvals) : null}
      {me.scopes.has(SCOPE.read) ? queue('/match', t('home.matchTitle'), counts.latestRunDay ? t('home.matchSub', { day: formatBusinessDate(counts.latestRunDay) }) : t('home.matchNone'), counts.match) : null}
    </>
  );
  return (
    <Panes area="home" list={list}>
      <div className="mh">
        <h1>{t(greetingKey(hour), { name: firstName(me.name) })}</h1>
        <p>{t(ops ? 'home.subOps' : 'home.subViewer')}</p>
      </div>
      <div className="stats" style={{ marginBottom: 16 }}>
        {ops ? (
          <div className="card stat">
            <div className="n" data-testid="count-repair">{counts.repair ?? '—'}</div>
            <div className="l">{t('home.statRepair')}</div>
          </div>
        ) : null}
        {approves ? (
          <div className="card stat">
            <div className="n" data-testid="count-approvals">{counts.approvals ?? '—'}</div>
            <div className="l">{t('home.statApprovals')}</div>
          </div>
        ) : null}
        {me.scopes.has(SCOPE.read) ? (
          <div className="card stat">
            <div className="n" data-testid="count-match">{counts.match ?? '—'}</div>
            <div className="l">{t('home.statMatch')}</div>
          </div>
        ) : null}
      </div>
      {ops ? (
        <div className="card">
          <div className="ch">
            <div>
              <h2>{t('home.oldest')}</h2>
              <p>{t('home.oldestSub')}</p>
            </div>
            <Link to="/repair" className="btn ghost">
              {t('home.openAll')} <Icon name="chev" size="sm" />
            </Link>
          </div>
          {oldest.isLoading ? <Skeleton rows={3} /> : null}
          {oldest.data && oldest.data.data.length === 0 ? <Empty title={t('repair.emptyTitle')} text={t('repair.emptyText')} /> : null}
          {oldest.data?.data.slice(0, 5).map((c) => (
            <Link key={c.caseId} to={`/repair/${encodeURIComponent(c.caseId)}`} className="row">
              <b>
                {formatMoney(c.amount)} · {c.paymentId}
              </b>
              <span />
              <span className="sub">
                <Status tone={c.ageing?.breached ? 'bad' : 'wait'}>{word('repair.reason', c.reasonCode)}</Status>
                <small>{c.ageing ? formatDuration(c.ageing.ageSeconds) : ''}</small>
              </span>
            </Link>
          ))}
        </div>
      ) : (
        <div className="card pad">
          <p>{t('home.viewerText')}</p>
          <p style={{ marginTop: 12 }}>
            <Link to="/search" className="btn secondary">
              {t('home.search')}
            </Link>
          </p>
        </div>
      )}
    </Panes>
  );
}
