import { useRef, useState } from 'react';
import { dayIsDerived, todayIso, type Schedule } from './schedule';

/** The request key of a try and the day its body carried, kept by the screen that outlives Review. */
export interface Kept {
  key: string | null;
  day: string | null;
}

/**
 * The day "now" stands for in a plan, fixed when Review opens (the bank's day, not the phone's clock at the tap).
 * Before the first try, a bank day that has moved on is not sent: Review shows the new day and waits for another tap.
 * After a try, every retry keeps the same day, so the body stays the same under the same key.
 */
export function useReviewDay(kept: Kept) {
  const [day, setDay] = useState<string>(() => (kept.key && kept.day) || todayIso());
  const tried = useRef<boolean>(!!kept.key && !!kept.day);
  const [moved, setMoved] = useState(false);

  return {
    /** The day to show and to send for a plan that starts now. */
    day,
    /** The day changed at the bank before anything was sent: what Review shows is new. */
    moved,
    /** True when the request may go. False means the day moved: nothing is sent and Review shows the new day. */
    allow(schedule: Schedule): boolean {
      if (!dayIsDerived(schedule)) return true;
      if (!tried.current) {
        const now = todayIso();
        if (now !== day) {
          setDay(now);
          setMoved(true);
          return false;
        }
      }
      tried.current = true;
      setMoved(false);
      return true;
    },
  };
}
