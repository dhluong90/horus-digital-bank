import { useState } from 'react';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';
import { endsTooEarly, isDay, isoOf, monthGrid, monthOfIso, repeatReady, todayIso, formatDate, type Repeat, type Schedule } from './schedule';
import { repeatLine } from './schedule';

const DOW = ['M', 'T', 'W', 'T', 'F', 'S', 'S'];

/** Why the repeat cannot be used yet, in the words of the end date. */
function EndsEarly({ schedule }: { schedule: Schedule }) {
  return endsTooEarly(schedule) ? (
    <p className="hint error" role="alert">
      {t('sched.ends.early')}
    </p>
  ) : null;
}

/** The When row on an amount screen: today or the day, and the repeat. */
export function WhenRow({ schedule, onOpen }: { schedule: Schedule; onOpen: () => void }) {
  const later = schedule.date !== null;
  const line = repeatLine(schedule) || t(later || schedule.repeat !== 'none' ? 'sched.checkDay' : 'sched.sentNow');
  return (
    <button type="button" className="vst whenrow" onClick={onOpen}>
      <span className="tx">
        <b>{later ? formatDate(schedule.date as string, schedule.repeat === 'YEARLY') : t('sched.today')}</b>
        {endsTooEarly(schedule) ? <span className="bad">{t('sched.ends.early')}</span> : <span>{line}</span>}
      </span>
      <Icon name="chev" />
    </button>
  );
}

function Option({ on, title, sub, onClick, children }: { on: boolean; title: string; sub?: string; onClick: () => void; children?: React.ReactNode }) {
  return (
    <div className={on ? 'opt on' : 'opt'}>
      <button type="button" role="radio" aria-checked={on} className="optmain" onClick={onClick}>
        <span className={on ? 'radio on' : 'radio'}>{on ? <Icon name="check" /> : null}</span>
        <span className="tx">
          <b>{title}</b>
          {sub ? <small>{sub}</small> : null}
        </span>
      </button>
      {children}
    </div>
  );
}

/** Pick today or a day, and open the repeat. */
export function WhenScreen({ schedule, onChange, onRepeat, onBack }: { schedule: Schedule; onChange: (s: Schedule) => void; onRepeat: () => void; onBack: () => void }) {
  const today = todayIso();
  const later = schedule.date !== null;
  const start = monthOfIso(schedule.date ?? today);
  const [page, setPage] = useState(start);
  const grid = monthGrid(page.year, page.month);
  const thisMonth = monthOfIso(today);
  const atFirst = page.year === thisMonth.year && page.month === thisMonth.month;
  const move = (by: number) => {
    const g = monthGrid(page.year, page.month + by);
    setPage({ year: g.year, month: g.month });
  };
  return (
    <div className="view">
      <AppBar title={t('sched.when')} onBack={onBack} />
      <div className="content">
        <div className="opts tight" role="radiogroup" aria-label={t('sched.when')}>
          <Option on={!later} title={t('sched.today')} sub={t('sched.sentNow')} onClick={() => onChange({ ...schedule, date: null })} />
          <Option
            on={later}
            title={t('sched.onDate')}
            sub={later ? formatDate(schedule.date as string, schedule.repeat === 'YEARLY') : t('sched.chooseDay')}
            onClick={() => onChange({ ...schedule, date: schedule.date ?? nextDay(today) })}
          />
        </div>
        {later ? (
          <div className="cal">
            <div className="mh">
              <button type="button" className="iconbtn" aria-label={t('sched.earlier')} disabled={atFirst} onClick={() => move(-1)}>
                <Icon name="back" />
              </button>
              <b aria-live="polite">{grid.label}</b>
              <button type="button" className="iconbtn" aria-label={t('sched.later')} onClick={() => move(1)}>
                <Icon name="chev" />
              </button>
            </div>
            <div className="grid" role="grid" aria-label={grid.label}>
              {DOW.map((d, i) => (
                <span key={i} className="dow" aria-hidden="true">
                  {d}
                </span>
              ))}
              {Array.from({ length: grid.blanks }, (_, i) => (
                <span key={`b${i}`} className="d" />
              ))}
              {Array.from({ length: grid.days }, (_, i) => {
                const day = i + 1;
                const iso = isoOf(grid, day);
                const past = iso <= today;
                const on = iso === schedule.date;
                return past ? (
                  <span key={day} className="d off">
                    <span>{day}</span>
                  </span>
                ) : (
                  <button key={day} type="button" className={on ? 'd on' : 'd'} aria-pressed={on} aria-label={formatDate(iso)} onClick={() => onChange({ ...schedule, date: iso })}>
                    <span>{day}</span>
                  </button>
                );
              })}
            </div>
          </div>
        ) : null}
        <p className="sline">
          <Icon name="shield" />
          <span>{later ? t('sched.shift') : t('sched.checkDay')}</span>
        </p>
        <div className="panelcard repeatcard">
          <button type="button" className="lrow" onClick={onRepeat}>
            <span className="tile">
              <Icon name="swap" />
            </span>
            <span className="tx">
              <b>{t('sched.repeat')}</b>
              <span>{schedule.repeat === 'none' ? t('sched.repeat.none') : repeatLine(schedule)}</span>
            </span>
            <Icon name="chev" />
          </button>
        </div>
        <EndsEarly schedule={schedule} />
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={onBack}>
          {t('common.done')}
        </button>
      </Dock>
    </div>
  );
}

/** The day after `iso`, for a first suggestion. Calendar arithmetic only. */
function nextDay(iso: string): string {
  const d = new Date(`${iso}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + 1);
  return d.toISOString().slice(0, 10);
}

const REPEATS: Repeat[] = ['none', 'WEEKLY', 'MONTHLY', 'YEARLY'];

export function RepeatScreen({ schedule, onChange, onBack }: { schedule: Schedule; onChange: (s: Schedule) => void; onBack: () => void }) {
  const ends = schedule.ends;
  const set = (repeat: Repeat) => onChange({ ...schedule, repeat });
  return (
    <div className="view">
      <AppBar title={t('sched.repeat')} onBack={onBack} />
      <div className="content">
        <div className="opts tight" role="radiogroup" aria-label={t('sched.repeat')}>
          {REPEATS.map((r) => (
            <Option key={r} on={schedule.repeat === r} title={t(r === 'none' ? 'sched.repeat.none' : (`sched.repeat.${r}` as MessageKey))} onClick={() => set(r)} />
          ))}
        </div>
        {schedule.repeat !== 'none' ? (
          <>
            <div className="caps endshead">{t('sched.ends')}</div>
            <div className="opts tight" role="radiogroup" aria-label={t('sched.ends')}>
              <Option
                on={ends.by === 'count'}
                title={t('sched.ends.after')}
                sub={t('sched.ends.afterN', { count: String(ends.by === 'count' ? ends.count : 6) })}
                onClick={() => onChange({ ...schedule, ends: { by: 'count', count: ends.by === 'count' ? ends.count : 6 } })}
              >
                {ends.by === 'count' ? (
                  <span className="stepper">
                    <button type="button" aria-label={t('sched.fewer')} disabled={ends.count <= 1} onClick={() => onChange({ ...schedule, ends: { by: 'count', count: ends.count - 1 } })}>
                      −
                    </button>
                    <b>{ends.count}</b>
                    <button type="button" aria-label={t('sched.more')} disabled={ends.count >= 999} onClick={() => onChange({ ...schedule, ends: { by: 'count', count: ends.count + 1 } })}>
                      +
                    </button>
                  </span>
                ) : null}
              </Option>
              <Option on={ends.by === 'date'} title={t('sched.ends.onDate')} onClick={() => onChange({ ...schedule, ends: { by: 'date', date: ends.by === 'date' ? ends.date : '' } })} />
            </div>
            {ends.by === 'date' ? (
              <>
                <label className="caps fieldlbl" htmlFor="ends-date">
                  {t('sched.ends.endDate')}
                </label>
                <div className="field">
                  <input id="ends-date" type="date" value={ends.date} min={schedule.date ?? todayIso()} onChange={(e) => onChange({ ...schedule, ends: { by: 'date', date: e.target.value } })} />
                </div>
                {isDay(ends.date) ? (
                  <p className="hint" data-testid="ends-date-words">
                    {formatDate(ends.date, true)}
                  </p>
                ) : null}
                <EndsEarly schedule={schedule} />
              </>
            ) : null}
          </>
        ) : null}
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={!repeatReady(schedule)} onClick={onBack}>
          {t('common.done')}
        </button>
      </Dock>
    </div>
  );
}
