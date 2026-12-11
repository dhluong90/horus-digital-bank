import type { StepUpChallenge } from '../../api/types';

function fromBase64Url(text: string): Uint8Array<ArrayBuffer> {
  const pad = '='.repeat((4 - (text.length % 4)) % 4);
  const bin = atob((text + pad).replace(/-/g, '+').replace(/_/g, '/'));
  const out = new Uint8Array(new ArrayBuffer(bin.length));
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

function toBase64Url(bytes: ArrayBuffer): string {
  let s = '';
  for (const b of new Uint8Array(bytes)) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** Face ID is a passkey assertion over the nonce the server gave. Returns the proof string for the verify call. */
export async function faceIdProof(challenge: StepUpChallenge): Promise<string> {
  const nonce = challenge.methodData?.['nonce'] ?? challenge.methodData?.['challenge'];
  if (!nonce || typeof navigator === 'undefined' || !navigator.credentials) throw new Error('no-passkey');
  const cred = (await navigator.credentials.get({
    publicKey: { challenge: fromBase64Url(nonce), userVerification: 'required', timeout: 60_000 },
  })) as PublicKeyCredential | null;
  if (!cred) throw new Error('no-passkey');
  const r = cred.response as AuthenticatorAssertionResponse;
  return JSON.stringify({
    id: cred.id,
    clientDataJSON: toBase64Url(r.clientDataJSON),
    authenticatorData: toBase64Url(r.authenticatorData),
    signature: toBase64Url(r.signature),
  });
}

/** True when this challenge can be answered with Face ID on this device. */
export function canUseFaceId(challenge: StepUpChallenge): boolean {
  return challenge.method === 'PASSKEY' && !!challenge.methodData && typeof navigator !== 'undefined' && !!navigator.credentials;
}
