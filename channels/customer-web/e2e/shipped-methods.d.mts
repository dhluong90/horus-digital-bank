/** The channel types payments-bff ships, in display order, from the text of its application.yml. */
export function shippedMethods(yaml: string): string[];
/** The methods list payments-bff answers with this configuration and bank profile: names, the way each added type is paid, its kinds of proxy, and direct debits. */
export function shippedMethodList(yaml: string, profile: string): { data: { type: string; available: boolean; displayName?: string; paidLike?: string; proxyMethods?: string[] }[]; directDebitsOffered: boolean };
/** The bank's name of each type it added, by the payment type payments uses. */
export function paymentTypeNames(yaml: string): Record<string, string>;
