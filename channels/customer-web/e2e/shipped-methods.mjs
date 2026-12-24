// The channel types of `payments-bff.methods.channel-types`, in the order of the file: the ways to pay the app is offered.
/** @param {string} yaml the text of the payments-bff application.yml @returns {string[]} */
export function shippedMethods(yaml) {
  const block = /^ {4}channel-types:[^\n]*\n((?: {6}[^\n]*\n)+)/m.exec(yaml)?.[1] ?? '';
  const types = [...block.matchAll(/^ {6}([A-Z0-9_]+):/gm)].map((m) => m[1]);
  if (types.length === 0) throw new Error('payments-bff.methods.channel-types was not found in application.yml');
  return types;
}
