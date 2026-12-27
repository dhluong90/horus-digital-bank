import type { ReactNode } from 'react';
import { Dock } from './Chrome';
import { Icon } from './Icon';
import { MoneyDisplay } from './Money';
import type { Money } from '../money';

export function Rows({ rows, focus }: { rows: ReadonlyArray<readonly [string, string]>; focus?: string }) {
  return (
    <dl className="panelcard" style={{ padding: '4px 16px' }}>
      {rows.map(([k, v]) => (
        <div className={k === focus ? 'kv focus' : 'kv'} key={k}>
          <dt>{k}</dt>
          <dd>{v}</dd>
        </div>
      ))}
    </dl>
  );
}

/** A finished step (`info`: it ended without a payment or an approval, such as a cancellation): one focal line, what happened to the money, one next action. */
export function Outcome(props: { kicker: string; title: string; sub: string; amount?: Money; icon?: 'check' | 'clock' | 'info'; rows: ReadonlyArray<readonly [string, string]>; note?: string; dock: ReactNode }) {
  return (
    <div className="view">
      <div className="content">
        <div className="oc">
          <div className={props.icon && props.icon !== 'check' ? 'terminus wait' : 'terminus'}>
            <Icon name={props.icon ?? 'check'} />
          </div>
          <div className={props.icon === 'info' ? 'caps' : 'caps accent'}>{props.kicker}</div>
          {props.amount ? <MoneyDisplay money={props.amount} className="amt disp" /> : null}
          <h2>{props.title}</h2>
          {props.sub ? <p>{props.sub}</p> : null}
        </div>
        <div className="oc-body">
          <Rows rows={props.rows} />
          {props.note ? <p className="hint">{props.note}</p> : null}
        </div>
      </div>
      <Dock>{props.dock}</Dock>
    </div>
  );
}

