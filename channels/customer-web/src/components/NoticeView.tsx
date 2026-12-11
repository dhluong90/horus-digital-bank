import { AppBar, Dock } from './Chrome';
import { Icon, type IconName } from './Icon';

interface Props {
  title: string;
  body: string;
  /** Grey for waits and outages, red when something must change. */
  tone: 'wait' | 'error';
  primary: { label: string; onClick: () => void; disabled?: boolean };
  secondary?: { label: string; onClick: () => void };
  onBack?: () => void;
  icon?: IconName;
}

/** An end state: what happened to the money first, then one next step. */
export function NoticeView({ title, body, tone, primary, secondary, onBack, icon }: Props) {
  return (
    <div className="view">
      {onBack ? <AppBar title="" onBack={onBack} /> : null}
      <div className="content">
        <div className={`notice ${tone}`} role="alert">
          <div className="mark">
            <Icon name={icon ?? (tone === 'error' ? 'x' : 'clock')} />
          </div>
          <h2>{title}</h2>
          <p>{body}</p>
        </div>
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={primary.disabled} onClick={primary.onClick}>
          {primary.label}
        </button>
        {secondary ? (
          <button type="button" className="btn quiet" onClick={secondary.onClick}>
            {secondary.label}
          </button>
        ) : null}
      </Dock>
    </div>
  );
}
