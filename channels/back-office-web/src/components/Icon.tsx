import { ICONS, type IconName } from './iconPaths';

export function Icon({ name, size }: { name: IconName; size?: 'sm' }) {
  // The paths are constants from iconPaths.ts, never user input.
  return <svg className={size === 'sm' ? 'ic sm' : 'ic'} viewBox="0 0 24 24" aria-hidden="true" focusable="false" dangerouslySetInnerHTML={{ __html: ICONS[name] }} />;
}
