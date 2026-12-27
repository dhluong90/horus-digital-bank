/** The channel types payments-bff ships, in display order, from the text of its application.yml. */
export function shippedMethods(yaml: string): string[];
/** The methods list payments-bff answers with this configuration: names, the way each added type is paid, and direct debits. */
export function shippedMethodList(yaml: string): { data: { type: string; available: boolean; displayName?: string; paidLike?: string }[]; directDebits: boolean };
