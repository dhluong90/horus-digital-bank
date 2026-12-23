// Icons from the signed-off prototype (design/prototype/payments-m5.html). Paths only; drawn with stroke currentColor.
export const ICONS = {
  mark: "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M5 14c2.3-2 4.7-2 7 0s4.7 2 7 0\"/><path d=\"M12 6v4\"/>",
  home: "<path d=\"M4 11l8-7 8 7v9h-5v-6H9v6H4z\"/>",
  tool: "<path d=\"M14.5 6.5a4 4 0 0 0 4.8 4.8L11 19.600a2.100 2.100 0 0 1-3-3l8.300-8.300\"/><path d=\"M14.500 6.500a4 4 0 0 1 4.800-4.200l-2.300 2.300.8 2.600 2.600.8 2.300-2.300\"/>",
  approve: "<circle cx=\"12\" cy=\"12\" r=\"8.500\"/><path d=\"M8 12.500l3 3 5-6\"/>",
  search: "<circle cx=\"11\" cy=\"11\" r=\"6.500\"/><path d=\"M16 16l4.500 4.500\"/>",
  match: "<path d=\"M4 8h12l-3-3M20 16H8l3 3\"/>",
  chev: "<path d=\"M9 5l7 7-7 7\"/>",
  arrow: "<path d=\"M4 12h14M13 6l6 6-6 6\"/>",
  check: "<path d=\"M6 12.500l4 4 8-9\"/>",
  x: "<path d=\"M6 6l12 12M18 6L6 18\"/>",
  lock: "<rect x=\"5\" y=\"10.500\" width=\"14\" height=\"10\" rx=\"2\"/><path d=\"M8 10.500V7.500a4 4 0 0 1 8 0v3\"/>",
  clock: "<circle cx=\"12\" cy=\"12\" r=\"8.500\"/><path d=\"M12 7.500V12l3 2\"/>",
  info: "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M12 11v6M12 7.500v.5\"/>",
  out: "<path d=\"M10 4H4v16h6M14 8l4 4-4 4M18 12H9\"/>",
  file: "<path d=\"M7 3h7l4 4v14H7z\"/><path d=\"M14 3v4h4M10 12h5M10 16h5\"/>",
  down: "<path d=\"M12 4v11M7 11l5 5 5-5M5 20h14\"/>",
  shield: "<path d=\"M12 3l7 3v5c0 5-3 8.500-7 10-4-1.500-7-5-7-10V6z\"/>",
  eye: "<path d=\"M2.500 12S6 5.500 12 5.500 21.500 12 21.500 12 18 18.500 12 18.500 2.500 12 2.500 12z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/>",
  warn: "<path d=\"M12 4l9 16H3z\"/><path d=\"M12 10v4.500M12 17v.5\"/>",
} as const;
export type IconName = keyof typeof ICONS;
