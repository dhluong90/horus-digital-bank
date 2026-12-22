/** A bill reference, card number or loan reference is personal data: after it is typed, only the last four characters show. */
export function maskReference(reference: string): string {
  const clean = reference.replace(/\s/g, '');
  return `••• ${clean.slice(-4)}`;
}

/** The format hint while typing. A pattern the app cannot read counts as fitting; the server's check decides. */
export function fitsFormat(regex: string, reference: string): boolean {
  const value = reference.replace(/\s/g, '').toUpperCase();
  if (value === '' || value.length > 35) return false;
  try {
    return new RegExp(regex).test(value);
  } catch {
    return true;
  }
}

/** What the app sends: no spaces, upper case, as the biller prints it. */
export function normaliseReference(reference: string): string {
  return reference.replace(/\s/g, '').toUpperCase();
}
