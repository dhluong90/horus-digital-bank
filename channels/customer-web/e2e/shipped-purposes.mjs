// The SWIFT purposes of one country in `payments.overseas.corridors`, in the order of the file: what the customer is offered.
/** @param {string} yaml the text of the payments application.yml @param {string} country @returns {{ code: string, label: string }[]} */
export function shippedPurposes(yaml, country) {
  const corridor = new RegExp(`^ {6}${country}:\\n((?: {8}[^\\n]*\\n)+)`, 'm').exec(yaml)?.[1] ?? '';
  const list = /^ {10}SWIFT:\n(?: {12}[^\n]*\n)*? {12}purposes: \{ ([^}]*) \}/m.exec(corridor)?.[1];
  if (!list) throw new Error(`payments.overseas.corridors.${country} has no SWIFT purposes in application.yml`);
  return list.split(', ').map((p) => ({ code: p.slice(0, 4), label: p.slice(6) }));
}
