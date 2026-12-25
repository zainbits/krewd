/** WebAuthn for Krewd: this browser's presence credential (Touch ID, Face ID, an Android phone's fingerprint) and the owner's passkey signing for it. */
import { b64, b64url, unb64url } from './b64'
import { IOS, presenceName } from './device'
import { withTap } from './tap'

export class WebAuthnError extends Error {}

function explain(e: unknown, what: string): never {
  const name = (e as DOMException)?.name
  if (name === 'NotAllowedError') throw new WebAuthnError(`${what} was cancelled or timed out.`)
  if (name === 'InvalidStateError') throw new WebAuthnError(`${what}: that key is already registered here.`)
  if (name === 'SecurityError') throw new WebAuthnError(`${what}: this address may not use passkeys for this site.`)
  throw new WebAuthnError(`${what} failed: ${(e as Error)?.message ?? e}`)
}

/** This browser's presence key: a credential made here, used only to confirm sensitive requests (secrets, keys). */
export async function makePresenceCredential(rpId: string, deviceId: string, name: string, challenge: Uint8Array<ArrayBuffer>) {
  let cred: PublicKeyCredential | null
  try {
    cred = (await withTap('This device\'s key', `Next, ${presenceName} makes this device's own key.`, 'Continue', () => navigator.credentials.create({
      publicKey: {
        rp: { id: rpId, name: 'Krewd' },
        user: { id: new TextEncoder().encode(`browser:${deviceId}`), name: `Krewd · ${name}`, displayName: `Krewd presence · ${name}` },
        challenge,
        pubKeyCredParams: [{ type: 'public-key', alg: -7 }],
        authenticatorSelection: { authenticatorAttachment: 'platform', residentKey: 'discouraged', userVerification: 'required' },
        attestation: 'none',
        timeout: 120_000,
      },
    }))) as PublicKeyCredential | null
  } catch (e) {
    explain(e, `Making this device's key with ${presenceName}${IOS ? ' (it is kept in Passwords: iCloud Keychain must be on)' : ''}`)
  }
  if (!cred) throw new WebAuthnError('No key was made.')
  const res = cred.response as AuthenticatorAttestationResponse
  const spki = res.getPublicKey()
  if (!spki || res.getPublicKeyAlgorithm() !== -7) throw new WebAuthnError('This authenticator made a key Krewd cannot use (P-256 only).')
  return {
    credentialId: b64url(cred.rawId),
    spki: new Uint8Array(spki),
    registration: { client_data: b64(res.clientDataJSON), attestation_object: b64(res.attestationObject) },
  }
}

export interface PasskeyAnswer {
  credential_id: string
  client_data: string
  authenticator_data: string
  signature: string
}

/** What the owner does with their key, said before the prompt where a tap is needed first (Safari). */
export const OWNER_TAP = 'Next, your Krewd key. Security key: hold it to the top of the phone. Phone passkey: pick the option for another device, then scan the QR code with that phone.'

/** A passkey's signature over [challenge]; [allow] limits it to those credentials (base64url ids). */
export async function signWithPasskey(rpId: string, challenge: Uint8Array<ArrayBuffer>, allow: string[], what: string, hints?: string[], tapText?: string): Promise<PasskeyAnswer> {
  let cred: PublicKeyCredential | null
  try {
    cred = (await withTap(what, tapText ?? `Next, ${presenceName} confirms it.`, 'Continue', () => navigator.credentials.get({
      publicKey: {
        rpId,
        challenge,
        allowCredentials: allow.map((id) => ({ type: 'public-key' as const, id: unb64url(id) })),
        userVerification: 'required',
        timeout: 180_000,
        ...(hints ? { hints } : {}),
      } as PublicKeyCredentialRequestOptions,
    }))) as PublicKeyCredential | null
  } catch (e) {
    explain(e, what)
  }
  if (!cred) throw new WebAuthnError(`${what}: no answer.`)
  const res = cred.response as AuthenticatorAssertionResponse
  return {
    credential_id: b64url(cred.rawId),
    client_data: b64(res.clientDataJSON),
    authenticator_data: b64(res.authenticatorData),
    signature: b64(res.signature),
  }
}

export const webauthnAvailable = () => typeof PublicKeyCredential !== 'undefined' && window.isSecureContext

/** A new owner key on a security key (YubiKey) for the passkey domain: cross-platform, with its PIN. */
export async function makeSecurityKey(rpId: string, challenge: Uint8Array<ArrayBuffer>, exclude: string[]) {
  let cred: PublicKeyCredential | null
  try {
    cred = (await withTap('The new security key', 'Next, the new key: its PIN and a touch.', 'Continue', () => navigator.credentials.create({
      publicKey: {
        rp: { id: rpId, name: 'Krewd' },
        user: { id: crypto.getRandomValues(new Uint8Array(16)), name: 'Krewd owner', displayName: 'Krewd owner key' },
        challenge,
        pubKeyCredParams: [{ type: 'public-key', alg: -7 }],
        authenticatorSelection: { authenticatorAttachment: 'cross-platform', residentKey: 'discouraged', userVerification: 'required' },
        excludeCredentials: exclude.map((id) => ({ type: 'public-key' as const, id: unb64url(id) })),
        attestation: 'none',
        timeout: 180_000,
        hints: ['security-key'],
      } as PublicKeyCredentialCreationOptions,
    }))) as PublicKeyCredential | null
  } catch (e) {
    explain(e, 'Registering the security key')
  }
  if (!cred) throw new WebAuthnError('No key was registered.')
  const res = cred.response as AuthenticatorAttestationResponse
  if (res.getPublicKeyAlgorithm() !== -7) throw new WebAuthnError('This key made a kind of key Krewd cannot use (P-256 only).')
  const transports = typeof res.getTransports === 'function' ? res.getTransports() : []
  return {
    credentialId: b64url(cred.rawId),
    registration: { client_data: b64(res.clientDataJSON), attestation_object: b64(res.attestationObject), transports },
  }
}
