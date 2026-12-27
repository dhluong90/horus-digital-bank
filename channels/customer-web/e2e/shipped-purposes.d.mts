/** The SWIFT purposes payments ships for a country, in display order, from the text of its application.yml. */
export function shippedPurposes(yaml: string, country: string): { code: string; label: string }[];
