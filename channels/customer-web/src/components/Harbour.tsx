import { useId } from 'react';

// The painted harbour: HDB blocks, Supertrees, a shophouse row on the quay, a bumboat and a frangipani branch.
// Drawn for this app (no stock art). Colours come from the time-of-day tokens in styles/harbour.css,
// so one drawing serves morning, day, dusk and night. Purely decorative: hidden from assistive tech.

const FLOWER_PETALS = [0, 72, 144, 216, 288];

function Frangipani({ x, y, scale = 1 }: { x: number; y: number; scale?: number }) {
  return (
    <g transform={`translate(${x} ${y}) scale(${scale})`}>
      <g className="hb-petal">
        {FLOWER_PETALS.map((r) => (
          <ellipse key={r} cx="0" cy="-7" rx="3.6" ry="7" transform={`rotate(${r})`} />
        ))}
      </g>
      <circle r="2.8" className="hb-pistil" />
    </g>
  );
}

const SHOPHOUSE_WINDOWS = 'M194 268v-16a6 6 0 0 1 12 0v16z M226 268v-16a6 6 0 0 1 12 0v16z M256 266v-18a6 6 0 0 1 12 0v18z M290 266v-18a6 6 0 0 1 12 0v18z M318 270v-16a6 6 0 0 1 12 0v16z M348 270v-16a6 6 0 0 1 12 0v16z M376 266v-16a6 6 0 0 1 12 0v16z';
const ROOFS = 'M184 238 L194 226 H238 L248 238Z M246 232 L256 220 H302 L312 232Z M308 240 L318 228 H360 L370 240Z M366 234 L374 224 H404 L412 234Z';

export function HarbourScene({ viewBox, align = 'xMidYMax slice', className }: { viewBox: string; align?: string; className?: string }) {
  const id = useId().replace(/:/g, '');
  const sky = `${id}-sky`;
  const sea = `${id}-sea`;
  const halo = `${id}-halo`;
  const grain = `${id}-grain`;
  return (
    <svg className={className ? `harbour ${className}` : 'harbour'} viewBox={viewBox} preserveAspectRatio={align} aria-hidden="true" focusable="false">
      <defs>
        <linearGradient id={sky} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" className="hb-sky-top" />
          <stop offset=".55" className="hb-sky-mid" />
          <stop offset="1" className="hb-sky-low" />
        </linearGradient>
        <linearGradient id={sea} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" className="hb-water-top" />
          <stop offset="1" className="hb-water-low" />
        </linearGradient>
        <radialGradient id={halo}>
          <stop offset="0" className="hb-halo-in" />
          <stop offset="1" className="hb-halo-out" />
        </radialGradient>
        <filter id={grain} x="0" y="0" width="100%" height="100%">
          <feTurbulence type="fractalNoise" baseFrequency=".9" numOctaves={2} seed={7} />
          <feColorMatrix values="0 0 0 0 .2  0 0 0 0 .15  0 0 0 0 .1  0 0 0 .55 0" />
        </filter>
      </defs>

      <rect x="-400" y="-400" width="1190" height="720" fill={`url(#${sky})`} />
      <circle cx="300" cy="208" r="80" fill={`url(#${halo})`} />
      <circle cx="300" cy="208" r="27" className="hb-sun" />
      <g className="hb-stars">
        <circle cx="250" cy="20" r="1.2" />
        <circle cx="300" cy="64" r="1" />
        <circle cx="232" cy="96" r="1.3" />
        <circle cx="370" cy="40" r="1" />
        <circle cx="282" cy="140" r="1" />
        <circle cx="200" cy="-60" r="1.1" />
        <circle cx="90" cy="-90" r=".9" />
        <circle cx="140" cy="30" r="1" />
        <circle cx="30" cy="-20" r="1.1" />
      </g>

      {/* far: HDB blocks with laundry-pole lines */}
      <g className="hb-far">
        <rect x="-60" y="210" width="44" height="70" />
        <rect x="-10" y="200" width="46" height="80" />
        <rect x="40" y="186" width="34" height="94" />
        <rect x="150" y="196" width="40" height="84" />
        <rect x="196" y="210" width="30" height="70" />
        <rect x="330" y="216" width="40" height="64" />
        <rect x="372" y="200" width="30" height="80" />
        <rect x="406" y="212" width="44" height="68" />
      </g>
      <g className="hb-far-line" strokeWidth="1.4">
        <path d="M44 196h26M44 204h26M44 212h26M44 220h26M44 228h26M44 236h26M44 244h26M44 252h26M44 260h26M154 206h32M154 214h32M154 222h32M154 230h32M154 238h32M154 246h32M154 254h32M-6 210h38M-6 220h38M-6 230h38M-6 240h38M-6 250h38" />
      </g>

      {/* Supertrees and the skyway */}
      <g>
        <path d="M86 300 L90 214 L94 300Z" className="hb-trunk" />
        <path d="M60 206 Q90 222 120 206 Q112 196 90 196 Q68 196 60 206Z" className="hb-canopy" />
        <path d="M66 204 L90 216 L114 204 M78 199 L90 216 L102 199" fill="none" className="hb-trunk-line" strokeWidth="1.2" />
        <path d="M128 300 L131 240 L134 300Z" className="hb-trunk" />
        <path d="M110 234 Q131 246 152 234 Q146 226 131 226 Q116 226 110 234Z" className="hb-canopy" />
        <path d="M116 232 L131 242 L146 232" fill="none" className="hb-trunk-line" strokeWidth="1.1" />
        <path d="M30 300 L33 252 L36 300Z" className="hb-trunk" />
        <path d="M14 247 Q33 257 52 247 Q47 240 33 240 Q19 240 14 247Z" className="hb-canopy" />
        <path d="M74 252 Q110 258 146 252" fill="none" className="hb-trunk-line" strokeWidth="2" />
      </g>

      {/* shophouse row on the quay */}
      <g>
        <path d="M184 238 L194 226 H238 L248 238Z" className="hb-roof-a" />
        <rect x="186" y="238" width="60" height="64" className="hb-wall-cream" />
        <rect x="186" y="238" width="60" height="5" className="hb-cornice-cream" />
        <path d="M192 302v-16a10 10 0 0 1 20 0v16z M220 302v-16a10 10 0 0 1 20 0v16z" className="hb-door" />

        <path d="M246 232 L256 220 H302 L312 232Z" className="hb-roof-b" />
        <rect x="248" y="232" width="62" height="70" className="hb-wall-mint" />
        <rect x="248" y="232" width="62" height="5" className="hb-cornice-mint" />
        <rect x="255" y="266" width="15" height="3" className="hb-sill" />
        <rect x="289" y="266" width="15" height="3" className="hb-sill" />
        <path d="M254 302v-16a10 10 0 0 1 20 0v16z M284 302v-16a10 10 0 0 1 20 0v16z" className="hb-door-2" />

        <path d="M308 240 L318 228 H360 L370 240Z" className="hb-roof-a" />
        <rect x="310" y="240" width="58" height="62" className="hb-wall-butter" />
        <rect x="310" y="240" width="58" height="5" className="hb-cornice-butter" />
        <path d="M316 302v-16a10 10 0 0 1 20 0v16z M342 302v-16a10 10 0 0 1 20 0v16z" className="hb-door" />

        <path d="M366 234 L374 224 H404 L412 234Z" className="hb-roof-b" />
        <rect x="368" y="234" width="40" height="68" className="hb-wall-rose" />

        <path d={SHOPHOUSE_WINDOWS} className="hb-window" />
        {/* evening wash over the painted walls, and lit windows */}
        <rect x="186" y="232" width="224" height="70" className="hb-shade" />
        <path d={ROOFS} className="hb-shade" />
        <path d={SHOPHOUSE_WINDOWS} className="hb-glow" />
        <g className="hb-lamp">
          <circle cx="202" cy="292" r="3" />
          <circle cx="264" cy="292" r="3" />
          <circle cx="326" cy="292" r="3" />
        </g>
      </g>

      {/* quay and river */}
      <rect x="-400" y="300" width="1190" height="8" className="hb-quay" />
      <rect x="-400" y="306" width="1190" height="240" fill={`url(#${sea})`} />
      <g className="hb-reflect">
        <rect x="186" y="310" width="60" height="26" />
        <rect x="248" y="310" width="62" height="30" />
        <rect x="310" y="310" width="58" height="22" />
      </g>
      <g className="hb-reflect-glow">
        <rect x="196" y="314" width="8" height="2" rx="1" />
        <rect x="258" y="318" width="8" height="2" rx="1" />
        <rect x="292" y="322" width="9" height="2" rx="1" />
        <rect x="320" y="316" width="8" height="2" rx="1" />
      </g>
      <g className="hb-ripple" strokeWidth="1.6" strokeLinecap="round" fill="none">
        <path d="M282 330h34M296 338h22M288 346h12" />
        <path d="M30 336h26M48 352h30M150 362h40M240 372h28M320 360h34M90 380h22M-40 350h30M430 344h26M410 376h36" />
        <path d="M60 404h30M210 412h44M330 398h26M20 436h40M150 446h28M280 440h50M100 474h36M230 486h26M340 470h30M40 512h28M180 520h40M300 508h34" />
      </g>

      {/* bumboat */}
      <g transform="translate(100 303) scale(.86)">
        <path d="M0 14 Q4 24 16 24 H70 Q82 24 88 10 L82 14 H6Z" className="hb-hull" />
        <path d="M6 14 H82" className="hb-hull-trim" strokeWidth="2" />
        <rect x="20" y="0" width="44" height="4" rx="2" className="hb-canopy-boat" />
        <path d="M24 4v10M40 4v10M56 4v10" className="hb-post" strokeWidth="1.6" />
        <circle cx="80" cy="15" r="1.6" className="hb-canopy-boat" />
        <path d="M0 30h88" className="hb-ripple" strokeWidth="1.6" strokeLinecap="round" />
      </g>

      {/* birds */}
      <g fill="none" className="hb-birds" strokeWidth="1.4" strokeLinecap="round">
        <path d="M252 196q4-4 8 0q4-4 8 0" />
        <path d="M272 184q3-3 6 0q3-3 6 0" />
      </g>

      <rect x="-400" y="-400" width="1190" height="946" filter={`url(#${grain})`} className="hb-grain" />

      {/* frangipani branch from the right edge */}
      <g>
        <path d="M400 112 C370 120 352 136 334 160 M362 128 C356 112 352 104 340 96" fill="none" className="hb-branch" strokeWidth="4" strokeLinecap="round" />
        <g className="hb-leaf">
          <path d="M336 158 C320 152 306 158 296 172 C312 176 326 172 336 158Z" />
          <path d="M338 160 C334 176 338 190 350 200 C354 184 350 170 338 160Z" />
          <path d="M342 98 C330 86 316 84 302 90 C314 102 330 104 342 98Z" />
          <path d="M340 96 C344 82 354 72 368 70 C364 84 354 94 340 96Z" />
        </g>
        <Frangipani x={330} y={150} />
        <Frangipani x={350} y={118} scale={0.8} />
      </g>
    </svg>
  );
}
