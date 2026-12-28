/** The bank code of this bank in the FAST participant list. Paying it asks Harbour Bank for the holder's name. */
export const OWN_BANK_CODE: string = import.meta.env['VITE_OWN_BANK_CODE'] ?? 'HORUSSGSG';


/**
 * How long a session lasts from sign-in, in minutes: `horus.session.idle-timeout` of customer-bff, which is also the life of its cookie.
 * Both must be equal: the API does not send it. The app uses it only to clear the screen in time; the bank decides when a session is over.
 */
const minutes = Number(import.meta.env['VITE_SESSION_MINUTES']);
export const SESSION_MINUTES: number = minutes >= 1 && minutes <= 1440 ? minutes : 30;
