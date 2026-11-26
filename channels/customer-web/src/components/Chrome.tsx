import type { ReactNode } from 'react';
import { t, type MessageKey } from '../i18n';
import { Icon, type IconName } from './Icon';

export type Tab = 'home' | 'pay' | 'activity' | 'payees' | 'profile';

const TABS: ReadonlyArray<{ id: Tab; icon: IconName }> = [
  { id: 'home', icon: 'home' },
  { id: 'pay', icon: 'plane' },
  { id: 'activity', icon: 'list' },
  { id: 'payees', icon: 'people' },
  { id: 'profile', icon: 'user' },
];

export function TabBar({ current, onSelect }: { current: Tab; onSelect: (tab: Tab) => void }) {
  return (
    <nav className="tabs" aria-label={t('tabs.label')}>
      {TABS.map(({ id, icon }) => (
        <button key={id} type="button" className="tab" aria-current={id === current ? 'page' : undefined} onClick={() => onSelect(id)}>
          <Icon name={icon} />
          {t(`tab.${id}` as MessageKey)}
        </button>
      ))}
    </nav>
  );
}

export function AppBar({ title, onBack, root }: { title: string; onBack?: () => void; root?: boolean }) {
  return (
    <header className={root ? 'appbar root' : 'appbar'}>
      {onBack ? (
        <button type="button" className="iconbtn" onClick={onBack} aria-label={t('common.back')}>
          <Icon name="back" />
        </button>
      ) : null}
      <h1>{title}</h1>
    </header>
  );
}

export function Dock({ children }: { children: ReactNode }) {
  return <div className="dock">{children}</div>;
}

export function ErrorBanner({ children }: { children: ReactNode }) {
  return (
    <p className="banner" role="alert">
      <Icon name="info" />
      <span>{children}</span>
    </p>
  );
}
