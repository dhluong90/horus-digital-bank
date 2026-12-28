import { useState, type FormEvent, type ReactNode } from 'react';
import { useAuth, useSession } from '../auth/AuthContext';
import { hasAnyScope } from '../auth/token';
import { appConfig, type AreaId } from '../config';
import { t, type MessageKey } from '../i18n';
import { navigate } from '../router';
import { Icon } from './Icon';
import { Link } from './Link';
import type { IconName } from './iconPaths';
import { useNavCounts } from '../features/home/useCounts';

const AREA_UI: Record<AreaId, { icon: IconName; label: MessageKey; path: string }> = {
  home: { icon: 'home', label: 'nav.home', path: '/' },
  repair: { icon: 'tool', label: 'nav.repair', path: '/repair' },
  approvals: { icon: 'approve', label: 'nav.approvals', path: '/approvals' },
  limits: { icon: 'lock', label: 'nav.limits', path: '/limits' },
  blocks: { icon: 'shield', label: 'nav.blocks', path: '/blocks' },
  search: { icon: 'search', label: 'nav.search', path: '/search' },
  match: { icon: 'match', label: 'nav.match', path: '/match' },
};

export function areaPath(id: AreaId): string {
  return AREA_UI[id].path;
}

export function areaLabel(id: AreaId): string {
  return t(AREA_UI[id].label);
}

function initials(name: string): string {
  return name
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((w) => w[0]?.toUpperCase() ?? '')
    .join('');
}

/** The navigation shows only the areas the token opens. The API still checks each call. */
export function Shell({ active, children }: { active: AreaId; children: ReactNode }) {
  const session = useSession();
  const { signOut } = useAuth();
  const cfg = appConfig();
  const counts = useNavCounts();
  const areas = cfg.areas.filter((a) => hasAnyScope(session, a.anyScope));
  const group = (g: 'work' | 'lookup') => areas.filter((a) => a.group === g);
  const item = (id: AreaId) => {
    const ui = AREA_UI[id];
    const n = counts[id];
    return (
      <Link key={id} to={ui.path} className={`ni${id === active ? ' on' : ''}`} {...(id === active ? { 'aria-current': 'page' as const } : {})}>
        <Icon name={ui.icon} />
        <span className="l">{t(ui.label)}</span>
        {n ? <span className="n">{n}</span> : null}
      </Link>
    );
  };
  return (
    <div className="app">
      <nav className="nav" aria-label={t('nav.label')}>
        <div className="brand">
          <Icon name="mark" />
          <div>
            <b>{cfg.tenantName}</b>
            <small>{t('brand.sub')}</small>
          </div>
        </div>
        <div className="ngrp">
          <span className="caps">{t('nav.work')}</span>
          {group('work').map((a) => item(a.id))}
        </div>
        {group('lookup').length > 0 ? (
          <div className="ngrp">
            <span className="caps">{t('nav.lookup')}</span>
            {group('lookup').map((a) => item(a.id))}
          </div>
        ) : null}
        <div className="me">
          <div className="who">
            <span className="av" aria-hidden="true">
              {initials(session.name)}
            </span>
            <div>
              <b data-testid="who-name">{session.name}</b>
              <span data-testid="who-role">{session.roleLabel}</span>
            </div>
          </div>
          <button type="button" className="btn ghost" onClick={signOut}>
            <Icon name="out" size="sm" />
            {t('nav.signOut')}
          </button>
        </div>
      </nav>
      <main className="main">{children}</main>
    </div>
  );
}

/** The bar above the panes: breadcrumb, the find box and the tenant. */
function Bar({ area, detail }: { area: AreaId; detail?: string | undefined }) {
  const [q, setQ] = useState('');
  const session = useSession();
  const canSearch = hasAnyScope(session, appConfig().areas.find((a) => a.id === 'search')?.anyScope ?? []);
  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (q.trim()) navigate('/search', false, { reference: q.trim() });
  };
  return (
    <header className="bar">
      <nav className="crumb" aria-label={t('crumb.label')}>
        <span>{t('crumb.root')}</span>
        <Icon name="chev" />
        {detail ? <Link to={AREA_UI[area].path}>{areaLabel(area)}</Link> : <b>{areaLabel(area)}</b>}
        {detail ? (
          <>
            <Icon name="chev" />
            <b>{detail}</b>
          </>
        ) : null}
      </nav>
      {canSearch ? (
        <form className="find" role="search" onSubmit={submit}>
          <Icon name="search" size="sm" />
          <input data-no-unsent aria-label={t('find.label')} placeholder={t('find.placeholder')} value={q} onChange={(e) => setQ(e.target.value)} />
        </form>
      ) : null}
      <span className="tenant">
        <b>{appConfig().tenantName}</b>
      </span>
    </header>
  );
}

/** One screen: the bar and the three panes (list, detail, action). */
export function Panes({ area, detail, list, children, side }: { area: AreaId; detail?: string | undefined; list?: ReactNode; children: ReactNode; side?: ReactNode }) {
  return (
    <>
      <Bar area={area} detail={detail} />
      <div className="panes" style={{ gridTemplateColumns: `${list ? 'var(--list-w) ' : ''}minmax(0,1fr)${side ? ' var(--side-w)' : ''}` }}>
        {list ? <section className="pane list">{list}</section> : null}
        <section className="pane mid">{children}</section>
        {side ? <aside className="pane side">{side}</aside> : null}
      </div>
    </>
  );
}
