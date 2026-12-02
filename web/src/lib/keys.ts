/**
 * This browser's place in Krewd, kept in IndexedDB: its id and name, its device key (a WebCrypto P-256 key whose
 * private half cannot be exported, not even by this page) and which WebAuthn credential is its presence key.
 *
 * What the server checks is the same as for a phone (security.py): the device key signs a nonce for each 12-hour
 * session (no prompt), and an owner key (a passkey) signed for this browser's keys once, at pairing.
 */
import { b64, sha256, utf8 } from './b64'

export interface BrowserDevice {
  id: string
  name: string
  key: CryptoKeyPair // private: non-extractable
  presence: { credentialId: string; rpId: string }
  created: number
}

const DB = 'krewd'
const STORE = 'device'

function open(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB, 1)
    req.onupgradeneeded = () => req.result.createObjectStore(STORE)
    req.onsuccess = () => resolve(req.result)
    req.onerror = () => reject(req.error ?? new Error('IndexedDB is not available'))
  })
}

async function tx<T>(mode: IDBTransactionMode, run: (s: IDBObjectStore) => IDBRequest): Promise<T> {
  const db = await open()
  try {
    return await new Promise<T>((resolve, reject) => {
      const req = run(db.transaction(STORE, mode).objectStore(STORE))
      req.onsuccess = () => resolve(req.result as T)
      req.onerror = () => reject(req.error ?? new Error('IndexedDB failed'))
    })
  } finally {
    db.close()
  }
}

export const loadDevice = () => tx<BrowserDevice | undefined>('readonly', (s) => s.get('this'))
export const saveDevice = (d: BrowserDevice) => tx<void>('readwrite', (s) => s.put(d, 'this'))
export const forgetDevice = () => tx<void>('readwrite', (s) => s.delete('this'))

export async function newDeviceKey(): Promise<CryptoKeyPair> {
  return crypto.subtle.generateKey({ name: 'ECDSA', namedCurve: 'P-256' }, false, ['sign', 'verify'])
}

export async function spki(key: CryptoKey): Promise<Uint8Array<ArrayBuffer>> {
  return new Uint8Array(await crypto.subtle.exportKey('spki', key))
}

/** WebCrypto gives ECDSA signatures as r||s; the server (like Android's keystore) uses DER. */
export function rawToDer(raw: Uint8Array): Uint8Array<ArrayBuffer> {
  const int = (b: Uint8Array) => {
    let i = 0
    while (i < b.length - 1 && b[i] === 0) i++
    let v = b.subarray(i)
    if (v[0] & 0x80) v = Uint8Array.of(0, ...v)
    return Uint8Array.of(0x02, v.length, ...v)
  }
  const half = raw.length / 2
  const r = int(raw.subarray(0, half))
  const s = int(raw.subarray(half))
  return Uint8Array.of(0x30, r.length + s.length, ...r, ...s)
}

export async function signDevice(key: CryptoKey, message: string): Promise<string> {
  const raw = new Uint8Array(await crypto.subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, key, utf8(message)))
  return b64(rawToDer(raw))
}

// What each key signs: the same texts as security.py.

export const deviceMessage = (purpose: string, nonce: string, pinSeen: string) => `krewd-device-v1\n${purpose}\n${nonce}\n${pinSeen}`

export const challengeParam = (purpose: string, nonce: string, payload: string) =>
  sha256(`krewd-u2f-v1\n${purpose}\n${nonce}\n${payload}`)

export async function pairPayload(deviceId: string, deviceKey: Uint8Array<ArrayBuffer>, presenceKey: Uint8Array<ArrayBuffer>, pinSeen: string) {
  return `${deviceId}|${b64(await sha256(deviceKey))}|${b64(await sha256(presenceKey))}|${pinSeen}`
}

export async function presenceMessage(nonce: string, method: string, path: string, body: Uint8Array<ArrayBuffer>) {
  return `krewd-presence-v1\n${nonce}\n${method.toUpperCase()}\n${path}\n${b64(await sha256(body))}`
}
