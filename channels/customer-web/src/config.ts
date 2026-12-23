/** The bank code of this bank in the FAST participant list. Paying it asks Harbour Bank for the holder's name. */
export const OWN_BANK_CODE: string = import.meta.env['VITE_OWN_BANK_CODE'] ?? 'HORUSSGSG';

/**
 * Direct debits (GIRO) are built against a contract that is still in review, so the screens stay off by default.
 * On for a build with VITE_FEATURE_GIRO=true, or for one browser with localStorage `horus.feature.giro` set to `on`.
 */
export function giroEnabled(): boolean {
  if (import.meta.env['VITE_FEATURE_GIRO'] === 'true') return true;
  try {
    return localStorage.getItem('horus.feature.giro') === 'on';
  } catch {
    return false;
  }
}
