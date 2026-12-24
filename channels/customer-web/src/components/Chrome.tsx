import type { ReactNode } from 'react';
import { t, type MessageKey } from '../i18n';
import { HarbourScene } from './Harbour';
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

/** `wait` is calm: not the customer's mistake, and nothing for them to change. */
export function ErrorBanner({ children, tone = 'error' }: { children: ReactNode; tone?: 'wait' | 'error' }) {
  return (
    <p className={tone === 'wait' ? 'banner calm' : 'banner'} role="alert">
      <Icon name="info" />
      <span>{children}</span>
    </p>
  );
}

/** The one frame of the payment journey: a short painted scene, a cream sheet rising over it, the action pinned in a dock.
 *  Only the screen title and the back button sit on the sky; figures sit on the sheet. */
export function JourneyView(props: {
  title?: string;
  onBack?: () => void;
  /** A root tab has a larger title and no back button. */
  root?: boolean;
  variant?: 'std' | 'sending' | 'receipt';
  /** Drawn on the top edge of the sheet (the receipt's success mark). */
  mark?: ReactNode;
  sheetClass?: string;
  children: ReactNode;
  /** Pinned below the sheet: keypad and dock. */
  after?: ReactNode;
}) {
  const variant = props.variant ?? 'std';
  const viewBox = variant === 'sending' ? '0 150 390 210' : '90 150 250 160';
  return (
    <div className={`view jv jv-${variant}`}>
      <HarbourScene className="scene" viewBox={viewBox} align="xMidYMid slice" />
      <div className={props.root ? 'jbar root' : 'jbar'}>
        {props.onBack ? (
          <button type="button" className="sbtn" onClick={props.onBack} aria-label={t('common.back')}>
            <Icon name="back" />
          </button>
        ) : null}
        {props.title ? <h1>{props.title}</h1> : null}
      </div>
      {props.mark ? <div className="jmark">{props.mark}</div> : null}
      <div className={props.sheetClass ? `content jsheet ${props.sheetClass}` : 'content jsheet'}>{props.children}</div>
      {props.after}
    </div>
  );
}

/** Label left, value right, on a hairline. */
export function JRow({ label, children, sub }: { label: string; children: ReactNode; sub?: string }) {
  return (
    <div className="jrow">
      <dt>{label}</dt>
      <dd>
        {children}
        {sub ? <small className="sub">{sub}</small> : null}
      </dd>
    </div>
  );
}
