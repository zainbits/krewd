/**
 * The Krewd server's API from this browser: same origin (the server serves this app), a bearer session made by
 * signing a nonce with the device key, renewed by itself when it ends. One fetch per request (the browser keeps the
 * connection alive and reuses it), every call with a deadline, GETs retried with backoff.
 */
import { b64, sha256, utf8 } from './b64'
import { deviceMessage, signDevice, presenceMessage, type BrowserDevice } from './keys'
import { signWithPasskey } from './webauthn'

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message)
  }
  /** The server looked at it and said no: the same request would fail the same way. */
  get refusal() {
    return this.status >= 400 && this.status < 500 && ![401, 408, 425, 429].includes(this.status)
  }
}

/** The device is no longer allowed (removed in Settings > Security, or Krewd was reset). */
export class Unpaired extends Error {}

export interface CallOptions {
  body?: unknown
  raw?: BodyInit
  headers?: Record<string, string>
  timeoutMs?: number
  signal?: AbortSignal
  /** GETs are retried on network errors and 5xx; set false for one try. */
  retry?: boolean
  auth?: boolean
  /** The answer may leave a cookie (POST /api/files/play). */
  cookies?: boolean
}

const sleep = (ms: number, signal?: AbortSignal) =>
  new Promise<void>((resolve) => {
    const t = setTimeout(resolve, ms)
    signal?.addEventListener('abort', () => { clearTimeout(t); resolve() }, { once: true })
  })

export const backoff = (attempt: number, base = 1000, cap = 30_000) =>
  Math.min(cap, base * 2 ** attempt) * (0.6 + Math.random() * 0.4)

async function detailOf(res: Response): Promise<string> {
  try {
    const j = await res.json()
    const d = j?.detail
    if (typeof d === 'string') return d
    if (Array.isArray(d)) return d.map((x) => x?.msg ?? String(x)).join('; ')
    return res.statusText || `HTTP ${res.status}`
  } catch {
    return res.statusText || `HTTP ${res.status}`
  }
}

export class Api {
  private session: string | null = null
  private renewing: Promise<string> | null = null

  constructor(public device: BrowserDevice | null) {}

  async nonce(purpose: string): Promise<any> {
    return this.call('POST', '/api/security/nonce', { body: { purpose }, auth: false })
  }

  /** A fresh 12-hour session: the device key signs a nonce (no prompt; the key never leaves this browser). */
  private renew(): Promise<string> {
    this.renewing ??= (async () => {
      try {
        const device = this.device
        if (!device) throw new Unpaired('This browser is not paired')
        const n = await this.nonce('session')
        const sig = await signDevice(device.key.privateKey, deviceMessage('session', n.nonce, ''))
        try {
          const r = await this.call('POST', '/api/security/session', { body: { device_id: device.id, nonce: n.nonce, pin_seen: '', sig }, auth: false })
          this.session = r.session
          return r.session as string
        } catch (e) {
          if (e instanceof ApiError && e.status === 401) throw new Unpaired('This browser was removed from Krewd')
          throw e
        }
      } finally {
        this.renewing = null
      }
    })()
    return this.renewing
  }

  setSession(session: string) {
    this.session = session
  }

  /** The bearer for the live WebSocket (a browser cannot put headers on one); [fresh] makes a new session first. */
  async bearer(fresh = false): Promise<string> {
    if (fresh) this.session = null
    return this.session ?? (await this.renew())
  }

  async call<T = any>(method: string, path: string, o: CallOptions = {}): Promise<T> {
    const res = await this.fetch(method, path, o)
    if (res.status === 204) return undefined as T
    const type = res.headers.get('content-type') ?? ''
    return (type.includes('json') ? await res.json() : await res.text()) as T
  }

  /** The raw response (files, images); errors are thrown as ApiError. */
  async fetch(method: string, path: string, o: CallOptions = {}): Promise<Response> {
    const retry = o.retry ?? method === 'GET'
    for (let attempt = 0; ; attempt++) {
      try {
        return await this.once(method, path, o, false)
      } catch (e) {
        const again = retry && attempt < 3 && !o.signal?.aborted && !(e instanceof Unpaired) &&
          (!(e instanceof ApiError) || e.status >= 500 || e.status === 429)
        if (!again) throw e
        await sleep(backoff(attempt, 700, 8000), o.signal)
      }
    }
  }

  private async once(method: string, path: string, o: CallOptions, renewed: boolean): Promise<Response> {
    const headers: Record<string, string> = { ...(o.headers ?? {}) }
    if (o.auth !== false) headers.Authorization = `Bearer ${this.session ?? (await this.renew())}`
    let body: BodyInit | undefined = o.raw
    if (o.body !== undefined) {
      headers['Content-Type'] = 'application/json'
      body = JSON.stringify(o.body)
    }
    const deadline = AbortSignal.timeout(o.timeoutMs ?? 20_000)
    const signal = o.signal ? AbortSignal.any([o.signal, deadline]) : deadline
    let res: Response
    try {
      res = await fetch(path, { method, headers, body, signal, cache: 'no-store', credentials: o.cookies ? 'same-origin' : 'omit', referrerPolicy: 'no-referrer' })
    } catch (e) {
      if (deadline.aborted && !o.signal?.aborted) throw new ApiError(0, 'Krewd did not answer in time')
      if (o.signal?.aborted) throw e
      throw new ApiError(0, 'Cannot reach Krewd')
    }
    if (res.status === 401 && o.auth !== false && !renewed) {
      this.session = null
      return this.once(method, path, o, true)
    }
    if (!res.ok) throw new ApiError(res.status, await detailOf(res))
    return res
  }

  /**
   * A sensitive request (a key, a secret): this browser's Touch ID key signs this exact method, path and body, like
   * the phone's fingerprint. The header goes with the request.
   */
  async presence(method: string, path: string, body: string, reason: string): Promise<string> {
    const device = this.device
    if (!device) throw new Unpaired('This browser is not paired')
    const n = await this.nonce('presence')
    const message = await presenceMessage(n.nonce, method, path, utf8(body))
    const answer = await signWithPasskey(device.presence.rpId, await sha256(message), [device.presence.credentialId], reason)
    return `${n.nonce}.${b64(utf8(JSON.stringify(answer)))}`
  }
}
