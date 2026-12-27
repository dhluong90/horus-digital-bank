// The channel types of `payments-bff.methods.channel-types`, in the order of the file: the ways to pay the app is offered.
/** @param {string} yaml the text of the payments-bff application.yml @returns {string[]} */
export function shippedMethods(yaml) {
  const block = /^ {4}channel-types:[^\n]*\n((?: {6}[^\n]*\n)+)/m.exec(yaml)?.[1] ?? '';
  const types = [...block.matchAll(/^ {6}([A-Z0-9_]+):/gm)].map((m) => m[1]);
  if (types.length === 0) throw new Error('payments-bff.methods.channel-types was not found in application.yml');
  return types;
}

/**
 * The answer payments-bff gives to GET /v1/payments/methods with this configuration, every type available: the bank's name and
 * the way it is paid for each of `proxy-types` (`names`), and whether it offers direct debits (`direct-debits`). The kinds of proxy
 * come from payments, which keeps them equal to `methods` of the payment type in the bank profile.
 * @param {string} yaml the text of the payments-bff application.yml
 * @param {string} profile the text of the bank's profile.yaml
 * @returns {{ data: { type: string, available: boolean, displayName?: string, paidLike?: string, proxyMethods?: string[] }[], directDebitsOffered: boolean }}
 */
export function shippedMethodList(yaml, profile) {
  const methods = /^ {2}methods:[^\n]*\n((?:(?: {4}[^\n]*)?\n)+)/m.exec(yaml)?.[1] ?? '';
  const proxy = (/^ {4}proxy-types:\s*\[([^\]]*)\]/m.exec(methods)?.[1] ?? '').split(',').map((s) => s.trim()).filter(Boolean);
  const namesBlock = /^ {4}names:[^\n]*\n((?: {6}[^\n]*\n)+)/m.exec(methods)?.[1] ?? '';
  const names = Object.fromEntries([...namesBlock.matchAll(/^ {6}([A-Z0-9_]+):\s*(.+?)\s*$/gm)].map((m) => [m[1], m[2]]));
  const paymentTypes = paymentTypeOf(yaml);
  const kinds = (type) => new RegExp(`^ {2}${paymentTypes[type]}:.*\\bmethods: \\[([^\\]]*)\\]`, 'm').exec(profile)?.[1].split(',').map((s) => s.trim());
  const directDebitsOffered = /^ {4}direct-debits:\s*(true|false)\b/m.exec(methods)?.[1] === 'true';
  const data = shippedMethods(yaml).map((type) => ({ type, available: true, ...(proxy.includes(type) ? { displayName: names[type], paidLike: 'PAYNOW_PROXY', proxyMethods: kinds(type) } : {}) }));
  return { data, directDebitsOffered };
}

/** The payment type behind each channel type. @param {string} yaml @returns {Record<string, string>} */
function paymentTypeOf(yaml) {
  const block = /^ {4}channel-types:[^\n]*\n((?: {6}[^\n]*\n)+)/m.exec(yaml)?.[1] ?? '';
  return Object.fromEntries([...block.matchAll(/^ {6}([A-Z0-9_]+):\s*([A-Z0-9_]+)/gm)].map((m) => [m[1], m[2]]));
}

/**
 * The bank's name of each payment type it added, by the payment type payments uses (the value in `channel-types`), as payments-bff
 * adds it to activity, receipts and limits.
 * @param {string} yaml the text of the payments-bff application.yml @returns {Record<string, string>}
 */
export function paymentTypeNames(yaml) {
  const paymentTypes = paymentTypeOf(yaml);
  return Object.fromEntries(shippedMethodList(yaml, '').data.filter((m) => m.displayName).map((m) => [paymentTypes[m.type], m.displayName]));
}
