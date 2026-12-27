import type { ReactElement } from 'react';
// One drawn icon family (from the approved prototype). Icons decorate a visible label; they are hidden from assistive tech.
const PATHS = {
  mark: ['M5 19c0-8.500 5.500-14 14-14 0 8.500-5.500 14-14 14z', 'M5 19l8-8'],
  chev: ['M9 5l7 7-7 7'],
  back: ['M15 5l-7 7 7 7'],
  swap: ['M5 9h13l-3-3M19 15H6l3 3'],
  updown: ['M8 4v15l-3-3M16 20V5l3 3'],
  bill: ['M6 3h12v18l-3-2-3 2-3-2-3 2z', 'M9 8h6M9 12h6'],
  people: ['M3.5 19c.6-3.2 2.8-5 5.5-5s4.9 1.8 5.5 5', 'M15.5 5.2a3 3 0 0 1 0 5.6M17.5 14.3c1.6.6 2.7 2.1 3 4.7'],
  shield: ['M12 3l7 3v5c0 5-3 8.5-7 10-4-1.5-7-5-7-10V6z'],
  home: ['M4 11l8-7 8 7v9h-5v-6H9v6H4z'],
  send: ['M4 12h14M13 6l6 6-6 6'],
  list: ['M8 7h12M8 12h12M8 17h12M4 7h.5M4 12h.5M4 17h.5'],
  user: ['M5 20c.8-3.8 3.6-6 7-6s6.2 2.2 7 6'],
  check: ['M6 12.5l4 4 8-9'],
  edit: ['M4 20h4L19 9l-4-4L4 16z', 'M13 7l4 4'],
  x: ['M6 6l12 12M18 6L6 18'],
  del: ['M9 6h11v12H9l-6-6z', 'M12 10l4 4M16 10l-4 4'],
  plane: ['M20.5 3.5L10 14M20.5 3.5l-6.5 17-3.5-6.5L4 10.5z'],
  info: ['M12 11v6M12 7.5v.5'],
  clock: ['M12 7.5V12l3 2'],
  out: ['M10 4H4v16h6M14 8l4 4-4 4M18 12H9'],
  pause: ['M10 9v6M14 9v6'],
  scan: ['M4 8V5h3M17 4h3v3M20 16v3h-3M7 20H4v-3', 'M8 12h8'],
  lock: ['M7.500 11V8a4.500 4.500 0 0 1 9 0v3', 'M5.500 11h13v9h-13z'],
  gauge: ['M4 17a8 8 0 0 1 16 0', 'M12 17l4-5'],
  down: ['M12 5v14M6 13l6 6 6-6'],
  undo: ['M9 7 4 12l5 5', 'M4 12h10a6 6 0 0 1 6 6'],
  share: ['M12 15V4M8 8l4-4 4 4', 'M5 13v6h14v-6'],
  bell: ['M6 17h12l-1.500-2.500V10a4.500 4.500 0 0 0-9 0v4.500z', 'M10 20h4'],
  bank: ['M3 10 12 4l9 6z', 'M5 10v8M9.500 10v8M14.500 10v8M19 10v8', 'M3 20h18'],
  wallet: ['M4 7.5h14.5a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1-1.5 1.5H5.5A1.5 1.5 0 0 1 4 18z', 'M4 7.5 15 4.5v3', 'M16 13.5h.01'],
} as const;

export type IconName = keyof typeof PATHS;

const EXTRA: Partial<Record<IconName, ReactElement>> = {
  people: <circle cx="9" cy="8" r="3.2" />,
  user: <circle cx="12" cy="8" r="3.6" />,
  info: <circle cx="12" cy="12" r="9" />,
  clock: <circle cx="12" cy="12" r="8.5" />,
  pause: <circle cx="12" cy="12" r="8.5" />,
};

export function Icon({ name }: { name: IconName }) {
  return (
    <svg className="ic" viewBox="0 0 24 24" aria-hidden="true" focusable="false">
      {EXTRA[name]}
      {PATHS[name].map((d) => (
        <path key={d} d={d} />
      ))}
    </svg>
  );
}
