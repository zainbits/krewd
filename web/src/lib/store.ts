/**
 * The web app's state and everything it does with the server: the first load, the live connection (a long poll on
 * /api/events from the last event seen; events are durable, so a drop loses nothing), the open chat's timeline, and
 * an outbox that keeps unsent messages in this browser until the server has them (a client id makes a resend safe).
 */
import { useSyncExternalStore } from 'react'
import { Api, ApiError, Unpaired, backoff } from './api'
import { forgetDevice, loadDevice, type BrowserDevice } from './keys'
import type { Approval, EngineInfo, KrewdEvent, NeedItem, Proposal, Routine, SecretAsk, Session, ChatRef } from './models'
import { isBusy } from './models'
import { Timeline, type ChatItem } from './timeline'

export interface LiveInfo { activity: string; since: number; kind: 'think' | 'read' | 'write' | 'needs'; steps: number }
export type Connection = { kind: 'online' } | { kind: 'connecting' } | { kind: 'offline'; reason: string }
export interface Upload { id: string; name: string; size: number; mime?: string | null }
export interface OutboxMsg {
  clientId: string
  sessionId: string
  text: string
  attachments: Upload[]
  chats: ChatRef[]
  delivery?: string | null
  state: 'sending' | 'failed' | 'stored'
  error?: string
  created: number
}
export interface Toast { id: number; text: string; action?: { label: string; run: () => void }; error?: boolean }

export interface State {
  phase: 'loading' | 'unpaired' | 'ready'
  device: { id: string; name: string } | null
  connection: Connection
  engines: EngineInfo[]
  sessions: Session[]
  approvals: Approval[]
  needs: NeedItem[]
  proposals: Proposal[]
  secrets: SecretAsk[]
  routines: Routine[]
  prefs: Record<string, any>
  workdir: string
  version: string
  live: Record<string, LiveInfo>
  chat: { id: string; items: ChatItem[]; loading: boolean; error?: string } | null
  outbox: OutboxMsg[]
  toasts: Toast[]
}

const OUTBOX_KEY = 'krewd.outbox'

function readOutbox(): OutboxMsg[] {
  try {
    const list = JSON.parse(localStorage.getItem(OUTBOX_KEY) ?? '[]')
    // Sends that were under way when the page closed go again.
    return Array.isArray(list) ? list.map((m: OutboxMsg) => ({ ...m, state: m.state === 'failed' ? 'failed' : 'sending' })) : []
  } catch {
    return []
  }
}

const upsert = <T extends { id: string }>(list: T[], item: T) => {
  const i = list.findIndex((x) => x.id === item.id)
  if (i < 0) return [item, ...list]
  const out = list.slice()
  out[i] = item
  return out
}

/** Pinned first, then newest (as the server lists them). */
const sortSessions = (list: Session[]) =>
  [...list].sort((a, b) => Number(!!b.pinned) - Number(!!a.pinned) || Date.parse(b.updated_at) - Date.parse(a.updated_at))

const faceKind = (kind?: string): LiveInfo['kind'] =>
  kind === 'read' || kind === 'search' || kind === 'fetch' ? 'read' : kind === 'think' ? 'think' : 'write'

export class Store {
  state: State = {
    phase: 'loading', device: null, connection: { kind: 'connecting' }, engines: [], sessions: [], approvals: [], needs: [],
    proposals: [], secrets: [], routines: [], prefs: {}, workdir: '', version: '', live: {}, chat: null, outbox: readOutbox(), toasts: [],
  }
  api = new Api(null)
  private listeners = new Set<() => void>()
  private timeline: Timeline | null = null
  private pending: KrewdEvent[] = []
  private lastSeq = 0
  private poll: AbortController | null = null
  private wake: (() => void) | null = null
  private running = false
  private flushing = false
  private readSent = new Map<string, number>()
  private liveTasks = new Map<string, { activity: string; since: number; kind: LiveInfo['kind']; tools: Set<string>; waiting: boolean }>()
  private toastSeq = 0

  subscribe = (fn: () => void) => {
    this.listeners.add(fn)
    return () => this.listeners.delete(fn)
  }

  private set(change: Partial<State> | ((s: State) => Partial<State>)) {
    const next = typeof change === 'function' ? change(this.state) : change
    this.state = { ...this.state, ...next }
    if ('outbox' in next) localStorage.setItem(OUTBOX_KEY, JSON.stringify(this.state.outbox))
    this.listeners.forEach((fn) => fn())
  }

  toast(text: string, opts: { action?: Toast['action']; error?: boolean; ms?: number } = {}) {
    const id = ++this.toastSeq
    this.set((s) => ({ toasts: [...s.toasts.slice(-2), { id, text, action: opts.action, error: opts.error }] }))
    setTimeout(() => this.set((s) => ({ toasts: s.toasts.filter((t) => t.id !== id) })), opts.ms ?? (opts.action ? 6000 : 4000))
  }

  dismissToast(id: number) {
    this.set((s) => ({ toasts: s.toasts.filter((t) => t.id !== id) }))
  }

  // start, pairing

  async start() {
    let device: BrowserDevice | undefined
    try {
      device = await loadDevice()
    } catch (e) {
      this.set({ phase: 'unpaired', connection: { kind: 'offline', reason: `This browser cannot keep keys: ${(e as Error).message}` } })
      return
    }
    if (!device) {
      this.set({ phase: 'unpaired' })
      return
    }
    this.api.device = device
    this.set({ device: { id: device.id, name: device.name } })
    this.connect()
  }

  /** Paired just now: the session from pairing is the first one. */
  paired(device: BrowserDevice, session: string) {
    this.api = new Api(device)
    this.api.setSession(session)
    this.set({ device: { id: device.id, name: device.name }, phase: 'loading' })
    this.connect()
  }

  async unpair(reason?: string) {
    this.halt()
    await forgetDevice().catch(() => undefined)
    this.api = new Api(null)
    this.set({ phase: 'unpaired', device: null, chat: null, sessions: [], connection: reason ? { kind: 'offline', reason } : { kind: 'connecting' } })
  }

  private halt() {
    this.running = false
    this.poll?.abort()
  }

  /** Look again now (back in front, network back): ends a wait or a poll that may be dead. */
  kick() {
    this.wake?.()
    this.poll?.abort()
  }

  private async connect() {
    if (this.running) return
    this.running = true
    let attempt = 0
    let loaded = false
    while (this.running) {
      try {
        if (!loaded) {
          await this.loadAll()
          loaded = true
          this.set({ phase: 'ready', connection: { kind: 'online' } })
          this.flush()
        }
        this.poll = new AbortController()
        const r = await this.api.call<{ events: KrewdEvent[]; last_seq: number }>('GET', `/api/events?after=${this.lastSeq}&wait=25`,
          { timeoutMs: 40_000, signal: this.poll.signal, retry: false })
        if (this.state.connection.kind !== 'online') {
          this.set({ connection: { kind: 'online' } })
          this.flush()
        }
        attempt = 0
        r.events.forEach((e) => this.handle(e))
        this.lastSeq = Math.max(this.lastSeq, r.last_seq)
      } catch (e) {
        if (!this.running) return
        if (e instanceof Unpaired) {
          await this.unpair('This browser was removed from Krewd (or Krewd was set up again). Pair it again.')
          return
        }
        if ((e as Error).name === 'AbortError' && this.poll?.signal.aborted) continue // kicked: poll again at once
        const reason = (e as Error).message || 'Cannot reach Krewd'
        this.set({ connection: attempt < 2 ? { kind: 'connecting' } : { kind: 'offline', reason } })
        await new Promise<void>((resolve) => {
          const t = setTimeout(resolve, backoff(attempt, 1000, 30_000))
          this.wake = () => { clearTimeout(t); resolve() }
        })
        this.wake = null
        attempt++
      }
    }
  }

  private async loadAll() {
    const st = await this.api.call<{ last_seq: number; engines: EngineInfo[]; workdir: string }>('GET', '/api/state')
    const [sessions, approvals, needs, proposals, secrets, routines, prefs, health] = await Promise.all([
      this.api.call<Session[]>('GET', '/api/sessions'),
      this.api.call<Approval[]>('GET', '/api/approvals?status=pending'),
      this.api.call<NeedItem[]>('GET', '/api/needs'),
      this.api.call<Proposal[]>('GET', '/api/proposals?status=pending'),
      this.api.call<SecretAsk[]>('GET', '/api/secrets'),
      this.api.call<Routine[]>('GET', '/api/routines'),
      this.api.call<Record<string, any>>('GET', '/api/prefs'),
      this.api.call<{ version: string }>('GET', '/api/health', { auth: false }),
    ])
    this.lastSeq = st.last_seq
    this.liveTasks.clear()
    for (const s of sessions) if (isBusy(s)) this.liveTask(s)
    this.set({
      engines: st.engines, workdir: st.workdir, sessions: sortSessions(sessions), approvals, needs, proposals,
      secrets: secrets.filter((x) => x.status === 'pending'), routines, prefs, version: health.version,
    })
    this.pushLive()
    if (this.state.chat) await this.loadChat(this.state.chat.id)
  }

  /** The agents' list again (their models fill in after a probe). */
  async refreshEngines() {
    const st = await this.api.call<{ engines: EngineInfo[] }>('GET', '/api/state')
    this.set({ engines: st.engines })
  }

  // live events

  private liveTask(s: Session) {
    let t = this.liveTasks.get(s.id)
    if (!t) {
      t = { activity: s.status === 'waiting' ? 'Needs your OK' : 'Working', since: Date.now(), kind: 'think', tools: new Set(), waiting: s.status === 'waiting' }
      this.liveTasks.set(s.id, t)
    }
    return t
  }

  private pushLive() {
    const live: Record<string, LiveInfo> = {}
    this.liveTasks.forEach((t, id) => { live[id] = { activity: t.activity, since: t.since, kind: t.waiting ? 'needs' : t.kind, steps: t.tools.size } })
    this.set({ live })
  }

  private handle(e: KrewdEvent) {
    const sid = e.session_id
    const p = e.payload ?? {}
    const t = this.liveTasks.get(sid)
    switch (e.kind) {
      case 'session': {
        const s = p as Session
        this.set((st) => ({ sessions: sortSessions(upsert(st.sessions, s)) }))
        if (isBusy(s)) this.liveTask(s)
        else this.liveTasks.delete(s.id)
        this.pushLive()
        break
      }
      case 'turn_start':
        if (t) { t.activity = 'Starting'; t.kind = 'think'; t.since = Date.now(); t.tools.clear(); this.pushLive() }
        break
      case 'tool':
        if (t) {
          t.tools.add(p.tool_call_id ?? String(e.seq))
          if (p.status !== 'completed' && p.status !== 'failed') { t.activity = p.title ?? 'Working'; t.kind = faceKind(p.kind) }
          this.pushLive()
        }
        break
      case 'text':
        if (t && !t.waiting) {
          const thought = p.role === 'thought'
          const next = thought ? 'Thinking' : 'Writing the reply'
          if (t.activity !== next) { t.activity = next; t.kind = thought ? 'think' : 'write'; this.pushLive() }
        }
        break
      case 'browser':
        if (t) {
          let host = p.url ?? ''
          try { host = new URL(p.url).host.replace(/^www\./, '') } catch { /* not a URL */ }
          t.activity = `Browsing ${host}`
          t.kind = 'read'
          this.pushLive()
        }
        break
      case 'needs': {
        const n = p as NeedItem
        this.set((st) => ({ needs: [...st.needs.filter((x) => x.id !== n.id), ...(n.status === 'open' ? [n] : [])] }))
        break
      }
      case 'routine':
        if (p.deleted) this.set((st) => ({ routines: st.routines.filter((r) => r.id !== p.id) }))
        else this.set((st) => ({ routines: upsert(st.routines, p as Routine) }))
        break
      case 'chat_deleted':
        this.chatGone(p.id)
        break
      case 'proposal': {
        const pr = p as Proposal
        this.set((st) => ({ proposals: [...st.proposals.filter((x) => x.id !== pr.id), ...(pr.status === 'pending' ? [pr] : [])] }))
        break
      }
      case 'secret': {
        const ask = p as SecretAsk
        this.set((st) => ({ secrets: [...st.secrets.filter((x) => x.id !== ask.id), ...(ask.status === 'pending' ? [ask] : [])] }))
        if (t) { t.waiting = ask.status === 'pending'; t.activity = t.waiting ? `Needs you: sign in on ${ask.site ?? 'a site'}` : 'Continuing'; this.pushLive() }
        break
      }
      case 'approval': {
        const a = p as Approval
        this.set((st) => ({ approvals: [...st.approvals.filter((x) => x.id !== a.id), ...(a.status === 'pending' ? [a] : [])] }))
        if (t) { t.waiting = a.status === 'pending'; t.activity = t.waiting ? `Needs your OK: ${a.tool?.title ?? 'a tool'}` : 'Continuing'; this.pushLive() }
        break
      }
    }
    const chat = this.state.chat
    if (chat && sid === chat.id) {
      if (!this.timeline) this.pending.push(e)
      else if (this.timeline.apply(e)) {
        this.set({ chat: { ...chat, items: this.timeline.snapshot() } })
        this.dropDelivered()
        this.markSeen()
      }
    }
  }

  private chatGone(id: string) {
    this.liveTasks.delete(id)
    this.set((st) => ({ sessions: st.sessions.filter((s) => s.id !== id), outbox: st.outbox.filter((m) => m.sessionId !== id) }))
    this.pushLive()
  }

  // the open chat

  async openChat(id: string | null) {
    if (this.state.chat?.id === id) return
    this.timeline = null
    this.pending = []
    if (!id) {
      this.set({ chat: null })
      return
    }
    this.set({ chat: { id, items: [], loading: true } })
    if (this.state.phase === 'ready') await this.loadChat(id)
  }

  private async loadChat(id: string) {
    const timeline = new Timeline()
    try {
      // The whole timeline, a page at a time (the server caps a page).
      let after = 0
      for (let page = 0; page < 20; page++) {
        const r = await this.api.call<{ events: KrewdEvent[]; last_seq: number }>('GET', `/api/sessions/${id}/events?after=${after}&limit=5000`)
        r.events.forEach((e) => timeline.apply(e))
        if (r.events.length < 5000) break
        after = r.last_seq
      }
    } catch (e) {
      if (this.state.chat?.id === id) this.set({ chat: { id, items: [], loading: false, error: (e as Error).message } })
      return
    }
    if (this.state.chat?.id !== id) return
    this.pending.forEach((e) => { if (e.session_id === id) timeline.apply(e) })
    this.pending = []
    this.timeline = timeline
    this.set({ chat: { id, items: timeline.snapshot(), loading: false } })
    this.dropDelivered()
    this.markSeen()
  }

  /** The open chat is on screen: tell the server it was seen up to the newest event (the unread dot goes, everywhere). */
  markSeen() {
    const chat = this.state.chat
    if (!chat || !this.timeline || document.visibilityState !== 'visible' || !document.hasFocus()) return
    const s = this.state.sessions.find((x) => x.id === chat.id)
    const seq = this.timeline.lastSeq
    if (!s?.unread || seq <= 0 || (this.readSent.get(chat.id) ?? -1) >= seq) return
    this.readSent.set(chat.id, seq)
    this.set((st) => ({ sessions: st.sessions.map((x) => (x.id === chat.id ? { ...x, unread: false } : x)) }))
    this.api.call<Session>('POST', `/api/sessions/${chat.id}/read`, { body: { seq } })
      .then((s2) => this.set((st) => ({ sessions: sortSessions(upsert(st.sessions, s2)) })))
      .catch((e) => {
        this.readSent.delete(chat.id)
        console.warn('marking chat read failed', chat.id, e)
      })
  }

  // sending

  /** Stored here first, then sent; it stays (and is retried) until the server has it. */
  send(sessionId: string, text: string, attachments: Upload[], chats: ChatRef[], delivery: string | null) {
    const msg: OutboxMsg = { clientId: crypto.randomUUID(), sessionId, text, attachments, chats, delivery, state: 'sending', created: Date.now() }
    this.set((st) => ({ outbox: [...st.outbox, msg] }))
    this.flush()
  }

  resend(clientId: string) {
    this.set((st) => ({ outbox: st.outbox.map((m) => (m.clientId === clientId ? { ...m, state: 'sending', error: undefined } : m)) }))
    this.flush()
  }

  discard(clientId: string) {
    this.set((st) => ({ outbox: st.outbox.filter((m) => m.clientId !== clientId) }))
  }

  private async flush() {
    if (this.flushing || this.state.phase !== 'ready') return
    this.flushing = true
    try {
      for (let attempt = 0; ; ) {
        const next = this.state.outbox.find((m) => m.state === 'sending')
        if (!next) return
        try {
          await this.api.call('POST', `/api/sessions/${next.sessionId}/messages`, {
            body: {
              text: next.text, attachments: next.attachments.map((a) => a.id), chats: next.chats.map((c) => ({ id: c.id })),
              client_id: next.clientId, ...(next.delivery ? { delivery: next.delivery } : {}),
            },
            retry: false, timeoutMs: 30_000,
          })
          attempt = 0
          // Gone once the chat shows it (its user event carries the client id), or now if that chat is not open.
          if (this.state.chat?.id !== next.sessionId || this.timeline?.clientIds.has(next.clientId)) this.discard(next.clientId)
          else this.set((st) => ({ outbox: st.outbox.map((m) => (m.clientId === next.clientId ? { ...m, state: 'stored' as const } : m)) }))
        } catch (e) {
          if (e instanceof ApiError && e.refusal) {
            this.set((st) => ({ outbox: st.outbox.map((m) => (m.clientId === next.clientId ? { ...m, state: 'failed', error: e.message } : m)) }))
            continue
          }
          if (attempt >= 6) return // the connection loop flushes again once Krewd answers
          await new Promise((r) => setTimeout(r, backoff(attempt++, 1000, 20_000)))
        }
      }
    } finally {
      this.flushing = false
    }
  }

  private dropDelivered() {
    const ids = this.timeline?.clientIds
    if (!ids || !this.state.outbox.some((m) => ids.has(m.clientId))) return
    this.set((st) => ({ outbox: st.outbox.filter((m) => !ids.has(m.clientId)) }))
  }

  async upload(file: File): Promise<Upload> {
    const r = await this.api.call<Upload>('POST', `/api/uploads?name=${encodeURIComponent(file.name || 'file')}`, {
      raw: file, headers: { 'Content-Type': file.type || 'application/octet-stream' }, timeoutMs: 15 * 60_000, retry: false,
    })
    return r
  }

  async newTask(body: Record<string, unknown>): Promise<Session> {
    const s = await this.api.call<Session>('POST', '/api/sessions', { body, timeoutMs: 60_000, retry: false })
    this.set((st) => ({ sessions: sortSessions(upsert(st.sessions, s)) }))
    if (isBusy(s)) { this.liveTask(s); this.pushLive() }
    return s
  }

  // actions

  private async act<T>(what: string, run: () => Promise<T>): Promise<T | undefined> {
    try {
      return await run()
    } catch (e) {
      this.toast(`${what}: ${(e as Error).message}`, { error: true })
      return undefined
    }
  }

  private gotSession = (s: Session | undefined) => {
    if (s) this.set((st) => ({ sessions: sortSessions(upsert(st.sessions, s)) }))
    return s
  }

  decide(approval: Approval, optionId: string) {
    this.set((st) => ({ approvals: st.approvals.filter((a) => a.id !== approval.id) }))
    return this.act('Answering', () => this.api.call('POST', `/api/approvals/${approval.id}`, { body: { option_id: optionId } }))
  }

  stop(id: string) {
    return this.act('Stopping', () => this.api.call('POST', `/api/sessions/${id}/cancel`))
  }

  patchSession(id: string, changes: Record<string, unknown>) {
    return this.act('Changing the chat', () => this.api.call<Session>('PATCH', `/api/sessions/${id}`, { body: changes })).then(this.gotSession)
  }

  setPinned(id: string, pinned: boolean) {
    return this.patchSession(id, { pinned })
  }

  /** Deleted after a short Undo; the server deletes it for good. */
  deleteSession(id: string) {
    const before = this.state.sessions
    let undone = false
    this.set((st) => ({ sessions: st.sessions.filter((s) => s.id !== id) }))
    if (this.state.chat?.id === id) this.openChat(null)
    this.toast('Chat deleted', { action: { label: 'Undo', run: () => { undone = true; this.set({ sessions: before }) } } })
    setTimeout(() => {
      if (!undone) this.act('Deleting the chat', () => this.api.call('DELETE', `/api/sessions/${id}`))
    }, 5000)
  }

  markUnread(id: string) {
    this.readSent.delete(id)
    return this.act('Marking unread', () => this.api.call<Session>('POST', `/api/sessions/${id}/read`, { body: { unread: true } })).then(this.gotSession)
  }

  /** The app's shared settings again (the phone may have shared new colours since this tab loaded). */
  async refreshPrefs() {
    try {
      const prefs = await this.api.call<Record<string, any>>('GET', '/api/prefs')
      if (JSON.stringify(prefs) !== JSON.stringify(this.state.prefs)) this.set(() => ({ prefs }))
    } catch { /* offline: the next return tries again */ }
  }

  /** Takes back a queued message before it runs (Edit and Remove on the queue above the composer). */
  withdraw(sessionId: string, messageId: string) {
    return this.act('Taking it back', () => this.api.call('POST', `/api/sessions/${sessionId}/messages/${messageId}/withdraw`, { retry: false }))
  }

  compact(id: string) {
    return this.act('Compacting', () => this.api.call('POST', `/api/sessions/${id}/compact`))
  }

  switchEngine(id: string, engine: string) {
    return this.act('Moving the chat', () => this.api.call('POST', `/api/sessions/${id}/engine`, { body: { engine } }))
  }

  needAction(item: NeedItem, action: string, until?: string | null) {
    const closes = action === 'done' || action === 'dismissed'
    this.set((st) => ({ needs: closes ? st.needs.filter((n) => n.id !== item.id) : st.needs }))
    const run = this.act('Updating the card', () =>
      this.api.call<NeedItem>('POST', `/api/needs/${item.id}`, { body: { action, ...(until !== undefined ? { until } : {}) } }))
    if (closes) {
      this.toast(action === 'done' ? `Done: ${item.title}` : `Dismissed: ${item.title}`, {
        action: { label: 'Undo', run: () => { void this.needAction(item, 'open', item.snoozed_until ?? null) } },
      })
    }
    return run
  }

  dismissProposal(p: Proposal) {
    this.set((st) => ({ proposals: st.proposals.filter((x) => x.id !== p.id) }))
    return this.act('Dismissing', () => this.api.call('POST', `/api/proposals/${p.id}/dismiss`))
  }

  async sendProposal(p: Proposal, body: Record<string, unknown>) {
    const r = await this.api.call<Proposal>('POST', `/api/proposals/${p.id}/send`, { body, timeoutMs: 60_000, retry: false })
    this.set((st) => ({ proposals: st.proposals.filter((x) => x.id !== p.id) }))
    return r
  }

  cancelSecret(ask: SecretAsk) {
    return this.act('Cancelling', () => this.api.call('POST', `/api/secrets/${ask.id}/cancel`))
  }

  async setPref(key: string, value: unknown) {
    this.set((st) => {
      const prefs = { ...st.prefs }
      if (value === null || value === undefined) delete prefs[key]
      else prefs[key] = value
      return { prefs }
    })
    await this.act('Saving the setting', () => this.api.call('PUT', `/api/prefs/${key}`, { body: { value: value ?? null } }))
  }

  runRoutine(id: string) {
    return this.act('Starting the routine', () => this.api.call('POST', `/api/routines/${id}/run`, { body: {} }))
  }

  /** A sent file, a handed-back file or a tool image, as a blob URL (they need this browser's session). */
  async blobUrl(path: string): Promise<string> {
    const res = await this.api.fetch('GET', path)
    return URL.createObjectURL(await res.blob())
  }

  /**
   * Hands a file to the browser's own download manager (its progress, its downloads list, no copy in this page):
   * Krewd gives a one-time ticket for it, posted in a form, since a plain download cannot send this browser's token.
   */
  async download(path: string, name: string) {
    await this.act(`Downloading ${name}`, async () => {
      const { ticket } = await this.api.call<{ ticket: string }>('POST', '/api/downloads', { body: { path, name } })
      const form = document.createElement('form')
      form.method = 'POST'
      form.action = '/api/downloads/fetch'
      form.style.display = 'none'
      const field = document.createElement('input')
      field.type = 'hidden'
      field.name = 'ticket'
      field.value = ticket
      form.appendChild(field)
      document.body.appendChild(form)
      form.submit()
      form.remove()
    })
  }
}

export const store = new Store()

export function useStore<T>(select: (s: State) => T): T {
  return useSyncExternalStore(store.subscribe, () => select(store.state))
}
