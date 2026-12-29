/**
 * The web app's state and everything it does with the server: the first load (/api/snapshot, one call), the live
 * connection (a WebSocket on /api/live from the last event seen; events are durable, so a drop loses nothing; an older
 * server gets the long poll on /api/events), the open chat's timeline, a copy of the lists and recent chats in this
 * browser (lib/cache.ts) so a reload shows them at once, and an outbox that keeps unsent messages in this browser until
 * the server has them (a client id makes a resend safe).
 */
import { useSyncExternalStore } from 'react'
import { Api, ApiError, Unpaired, backoff } from './api'
import { forgetDevice, loadDevice, type BrowserDevice } from './keys'
import type { Approval, Ask, BrowserTabRef, EngineInfo, KrewdEvent, NeedItem, Proposal, Reminder, Routine, SecretAsk, Session, ChatRef, SharedLocation, Wait } from './models'
import { isBusy } from './models'
import { positionIn, type Board, type BoardCard, type BoardResources, type Stage, type StartAnswer, type StopList } from './board'
import { Timeline, type ChatItem, type Note } from './timeline'
import { projectOf, type Project } from './projects'
import type { Fold, Side } from './pip'
import { clearAll as clearCache, forgetChat, readChat, readState, saveChat, saveState } from './cache'
import { connLog, sendConnLog } from './connlog'
import { isBack, RESTART_LOST_MS } from './connPill'
import { clearDraft, saveDraft } from './draft'
import { incoming } from './refs'
import { IOS, isTouch, presenceName } from './device'
import { TapCancelled, withTap } from './tap'

/** Not connected for this long: "Offline" with the reason (before it, "Reconnecting"). */
const OFFLINE_AFTER_MS = 15_000
/** "Krewd is back" stays this long. */
const BACK_MS = 4000
/** How often the live connection is checked while the tab is in front, and behind it. */
const PING_VISIBLE_MS = 15_000
const PING_HIDDEN_MS = 60_000
/** A ping not answered within this means the connection is dead. */
const PONG_TIMEOUT_MS = 5_000
/** Back in front: a connection silent this long is checked, and must answer within RESUME_CHECK_MS. */
const FRESH_MS = 5_000
const RESUME_CHECK_MS = 2_500
/** Stopping a card waits for its turn and its programs to end. */
const STOP_TIMEOUT_MS = 75_000
/** The live connection must say it is ready within this. */
const HELLO_TIMEOUT_MS = 8_000

/** The live connection was ended on purpose (a network change): connect again at once. */
class Kicked extends Error {}

interface Snapshot {
  version: string; last_seq: number; engines: EngineInfo[]; workdir: string; sessions: Session[]; approvals: Approval[]
  needs: NeedItem[]; proposals: Proposal[]; secrets: SecretAsk[]; asks: Ask[]; routines: Routine[]; reminders: Reminder[]
  prefs: Record<string, any>
  board?: { board: Board; cards: BoardCard[] } | null // from 0.66
  projects?: Project[] // from 0.68
  waits?: Wait[] // from 0.77
}

/** What is kept of the lists between loads (requests that need an answer now are not: they come fresh). */
interface CachedState {
  device: string; saved: string; engines: EngineInfo[]; workdir: string; sessions: Session[]; needs: NeedItem[]
  routines: Routine[]; reminders: Reminder[]; prefs: Record<string, any>; version: string; board?: Board | null; cards?: BoardCard[]
  projects?: Project[] | null
}

/** Which of State's fields are kept by [CachedState]: a change to one saves the copy again. */
const CACHED_KEYS = ['sessions', 'needs', 'routines', 'reminders', 'prefs', 'engines', 'board', 'cards', 'projects'] as const

export interface LiveInfo { activity: string; since: number; kind: 'think' | 'read' | 'write' | 'needs'; steps: number }
/** online; connecting (the first time); reconnecting (was online, trying again); offline (OFFLINE_AFTER_MS of failing); nonetwork. */
export type Connection =
  | { kind: 'online' } | { kind: 'connecting' } | { kind: 'reconnecting'; reason?: string }
  | { kind: 'offline'; reason: string } | { kind: 'nonetwork' }
export interface Upload { id: string; name: string; size: number; mime?: string | null }
export interface OutboxMsg {
  clientId: string
  sessionId: string
  text: string
  attachments: Upload[]
  chats: ChatRef[]
  notes?: Note[]
  delivery?: string | null
  /** In the chat of a card that is not in progress: "free" (first in line while a heavy card runs) or "now". */
  when?: string | null
  /** A queued message's edit being saved: that message, and its browser tabs that stay. */
  edits?: string
  tabs?: BrowserTabRef[]
  state: 'sending' | 'failed' | 'stored'
  error?: string
  created: number
}
/** A queued message being edited in this browser: its text, files and chats are the draft [editKey], its notes too. */
export interface MessageEdit { messageId: string; tabs: BrowserTabRef[] }
/** The draft key of a chat's edit, next to the chat's own draft, which stays as it is meanwhile. */
export const editKey = (sessionId: string) => `edit:${sessionId}`
type UserItem = Extract<ChatItem, { type: 'user' }>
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
  asks: Ask[]
  routines: Routine[]
  /** Reminders: pending ones by their time, then fired ones, newest first (as the server lists them). */
  reminders: Reminder[]
  /** What chats wait for, the failed first, then the soonest (as the server lists them). */
  waits: Wait[]
  prefs: Record<string, any>
  /** The task board (lib/board.ts); null from a server without one. */
  board: Board | null
  cards: BoardCard[]
  /** Every project (lib/projects.ts), the one used last first; null from a server without them. */
  projects: Project[] | null
  /** Home's opened rows (Pinned, projects) by key, until the page is loaded again; `all`: past the first few chats. */
  folds: Record<string, 'open' | 'all'>
  /** The row on Home to point out for a moment: a project's id, or a chat's. */
  flash: { id: string; seq: number } | null
  boardResources: BoardResources | null
  workdir: string
  version: string
  /** For the pill at the top (lib/connPill): when the server said it restarts, and when the connection was lost (0: neither). */
  restartingSince: number
  downSince: number
  /** It answers again: said for a few seconds, or, with a newer web app to load, until that is done or dismissed. */
  back: { version: string; reload: boolean } | null
  live: Record<string, LiveInfo>
  /** [fresh]: loaded from the server, not only from the copy kept here. */
  chat: { id: string; items: ChatItem[]; loading: boolean; fresh?: boolean; error?: string } | null
  outbox: OutboxMsg[]
  /** Queued messages being edited here, by chat. */
  edits: Record<string, MessageEdit>
  /** Margin notes on parts of agent replies, waiting for the chat's next message (kept in this browser). */
  notes: Record<string, Note[]>
  /**
   * The picture-in-picture the owner folded into a tab at the chat's edge, per chat: for the `browser_view.key` it was
   * folded at (that turn and after it); the next turn that browses comes with a new key and opens it again.
   */
  pipFolds: Record<string, Fold>
  /** Tabs the live view found closed: never shown as picture-in-picture again. */
  goneTabs: string[]
  /** Archived chats, newest first (Settings > Chats & storage, the list's Archived link); null until loaded. */
  archived: Session[] | null
  toasts: Toast[]
}

/** The archived list after a chat changed: it joins when archived and leaves when not. */
function followArchived(list: Session[] | null, s: Session): Session[] | null {
  if (!list) return list
  const rest = list.filter((x) => x.id !== s.id)
  return s.archived ? [s, ...rest] : rest
}

const OUTBOX_KEY = 'krewd.outbox'
const NOTES_KEY = 'krewd.notes'
const EDITS_KEY = 'krewd.edits'
/** At most this many margin notes in one message (the server takes 20), each quoting at most this much. */
export const MAX_NOTES = 20
const MAX_QUOTE = 4000

function readMap<T>(key: string): Record<string, T> {
  try {
    const all = JSON.parse(localStorage.getItem(key) ?? '{}')
    return all && typeof all === 'object' && !Array.isArray(all) ? all : {}
  } catch {
    return {}
  }
}

function readOutbox(): OutboxMsg[] {
  try {
    const list = JSON.parse(localStorage.getItem(OUTBOX_KEY) ?? '[]')
    // Sends that were under way when the page closed go again.
    return Array.isArray(list) ? list.map((m: OutboxMsg) => ({ ...m, state: m.state === 'failed' ? 'failed' : 'sending' })) : []
  } catch {
    return []
  }
}

/** Pending first by their time, then fired ones, newest first. */
const sortReminders = (list: Reminder[]) => [...list].sort((a, b) =>
  a.status !== b.status ? (a.status === 'pending' ? -1 : 1)
    : a.status === 'pending' ? a.due_at.localeCompare(b.due_at) : (b.fired_at ?? '').localeCompare(a.fired_at ?? ''))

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
    proposals: [], secrets: [], asks: [], routines: [], reminders: [], waits: [], prefs: {}, board: null, cards: [], projects: null, folds: {}, flash: null, boardResources: null, workdir: '', version: '', restartingSince: 0, downSince: 0, back: null, live: {}, chat: null, outbox: readOutbox(), notes: readMap<Note[]>(NOTES_KEY), edits: readMap<MessageEdit>(EDITS_KEY), pipFolds: {}, goneTabs: [], archived: null, toasts: [],
  }
  api = new Api(null)
  private listeners = new Set<() => void>()
  private timeline: Timeline | null = null
  private pending: KrewdEvent[] = []
  private lastSeq = 0
  private poll: AbortController | null = null
  private wake: (() => void) | null = null
  private ws: WebSocket | null = null
  /** Set while the live connection is up: pings now and ends it unless answered within the deadline. */
  private checkLive: ((deadlineMs: number) => void) | null = null
  /** Why the live connection is being closed on purpose (null: it was not). */
  private closeReason: string | null = null
  private lastHeard = 0
  private downSince = 0
  private offlineTimer: ReturnType<typeof setTimeout> | undefined
  private cacheTimer: ReturnType<typeof setTimeout> | undefined
  private chatSaveTimer: ReturnType<typeof setTimeout> | undefined
  /** The open chat's events as received, for the copy kept in this browser. */
  private chatEvents: KrewdEvent[] = []
  private useLive = true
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
    if ('notes' in next) localStorage.setItem(NOTES_KEY, JSON.stringify(this.state.notes))
    if ('edits' in next) localStorage.setItem(EDITS_KEY, JSON.stringify(this.state.edits))
    if (CACHED_KEYS.some((k) => k in next)) this.saveCacheSoon()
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
    await clearCache()
    this.api = new Api(null)
    this.set({ phase: 'unpaired', device: null, chat: null, sessions: [], connection: reason ? { kind: 'offline', reason } : { kind: 'connecting' } })
  }

  private halt() {
    this.running = false
    this.poll?.abort()
    this.closeLive('stopped')
  }

  /**
   * Check the connection now (the tab is back in front, the network is back). A live connection heard from in the
   * last few seconds is kept; otherwise it must answer a ping within RESUME_CHECK_MS or it is replaced at once. A
   * network change always reconnects (the old socket may be on a route that is gone).
   */
  kick(why: 'visible' | 'network' = 'visible') {
    connLog('kick', { why, ws: this.ws?.readyState ?? null, heard_ms: this.lastHeard ? Date.now() - this.lastHeard : null })
    this.wake?.()
    if (why === 'network') {
      this.closeLive('network')
      this.poll?.abort()
      return
    }
    if (this.ws?.readyState === WebSocket.OPEN) {
      if (Date.now() - this.lastHeard >= FRESH_MS) this.checkLive?.(RESUME_CHECK_MS)
    } else {
      this.poll?.abort()
    }
  }

  private async connect() {
    if (this.running) return
    this.running = true
    let attempt = 0
    let loaded = false
    await this.restoreCache()
    while (this.running) {
      try {
        if (!loaded) {
          const t0 = Date.now()
          await this.loadAll()
          loaded = true
          this.online('loaded', t0)
          void this.loadArchived()
        }
        const reset = () => { attempt = 0 }
        if (this.useLive) await this.runLive(reset)
        else await this.pollOnce(reset)
      } catch (e) {
        if (!this.running) return
        if (e instanceof Unpaired) {
          await this.unpair('This browser was removed from Krewd (or Krewd was set up again). Pair it again.')
          return
        }
        if (e instanceof Kicked) continue // on purpose: connect again at once
        if (e instanceof ApiError && e.status === 401) {
          // The session ran out (or the server restarted): a new one from the device key, then at once again.
          try {
            await this.api.bearer(true)
            continue
          } catch (again) {
            if (again instanceof Unpaired) {
              await this.unpair('This browser was removed from Krewd (or Krewd was set up again). Pair it again.')
              return
            }
          }
        }
        if ((e as Error).name === 'AbortError' && this.poll?.signal.aborted) continue // kicked: poll again at once
        this.down((e as Error).message || 'Cannot reach Krewd')
        await new Promise<void>((resolve) => {
          // While the server restarts, every second, so this page is back as soon as it is.
          const restarting = Date.now() - this.state.restartingSince < RESTART_LOST_MS
          const t = setTimeout(resolve, restarting ? 1000 : backoff(attempt, 500, 15_000))
          this.wake = () => { clearTimeout(t); resolve() }
        })
        this.wake = null
        attempt++
      }
    }
  }

  dismissBack() { this.set({ back: null }) }

  /** The live connection is there (again), on a server of this [version]. */
  private answered(version: string) {
    const { restartingSince, version: before } = this.state
    const back = isBack(restartingSince, before, version)
    this.set({ restartingSince: 0, ...(version ? { version } : {}) })
    if (!back) return
    const said = { version, reload: false }
    this.set({ back: said })
    setTimeout(() => { if (this.state.back === said) this.set({ back: null }) }, BACK_MS)
    // The build this server hands out (./master.sh web leaves its version there): a newer one is offered.
    void fetch('/version.txt', { cache: 'no-store', signal: AbortSignal.timeout(10_000) }).then(async (r) => {
      const web = r.ok ? (await r.text()).trim() : ''
      if (/^\d+\.\d+\.\d+$/.test(web) && web !== __KREWD_VERSION__) this.set({ back: { version: web, reload: true } })
    }).catch((e) => connLog('version', { error: String(e) })) // asked again after the next restart
  }

  /** Connected (again): the state says so at once, unsent messages go, and the log goes to the server. */
  private online(why: string, since?: number) {
    clearTimeout(this.offlineTimer)
    const downFor = this.downSince ? Date.now() - this.downSince : 0
    this.downSince = 0
    if (this.state.downSince) this.set({ downSince: 0 })
    if (this.state.connection.kind !== 'online') {
      connLog('online', { why, down_ms: downFor, took_ms: since ? Date.now() - since : undefined, live: this.useLive })
      this.set({ phase: 'ready', connection: { kind: 'online' } })
    }
    this.flush()
    void sendConnLog((entries) => this.api.call('POST', '/api/client-log', { body: { client: 'web', entries }, retry: false }))
      .catch(() => undefined) // kept here and sent with the next connection
  }

  /**
   * Not connected: "Reconnecting" (or "Connecting" before the first load) while it retries, "No network" when the
   * computer has none, and "Offline" with the reason only after OFFLINE_AFTER_MS of failing.
   */
  private down(reason: string) {
    if (!this.downSince) this.set({ downSince: (this.downSince = Date.now()) })
    connLog('down', { reason, down_ms: Date.now() - this.downSince, online: navigator.onLine })
    const show = () => {
      const long = Date.now() - this.downSince >= OFFLINE_AFTER_MS
      const loaded = this.state.phase === 'ready'
      const connection: Connection = !navigator.onLine ? { kind: 'nonetwork' }
        : long ? { kind: 'offline', reason } : loaded ? { kind: 'reconnecting', reason } : { kind: 'connecting' }
      if (JSON.stringify(connection) !== JSON.stringify(this.state.connection)) this.set({ connection })
    }
    show()
    clearTimeout(this.offlineTimer)
    const left = OFFLINE_AFTER_MS - (Date.now() - this.downSince)
    if (left > 0) this.offlineTimer = setTimeout(() => { if (this.downSince) show() }, left + 50)
  }

  /**
   * The live connection: one WebSocket (see /api/live in docs/api.md) that brings every new event as it happens.
   * Pings every PING_VISIBLE_MS while the tab is in front (PING_HIDDEN_MS behind), and a ping not answered within
   * PONG_TIMEOUT_MS ends it. Resolves never; rejects when it ends ([Kicked] when ended on purpose).
   */
  private runLive(onReady: () => void): Promise<void> {
    return new Promise<void>((resolve, reject) => {
      void resolve
      let done = false
      let pingTimer: ReturnType<typeof setTimeout> | undefined
      let pongTimer: ReturnType<typeof setTimeout> | undefined
      let helloTimer: ReturnType<typeof setTimeout> | undefined
      let ws: WebSocket
      const finish = (e: Error) => {
        if (done) return
        done = true
        clearTimeout(pingTimer); clearTimeout(pongTimer); clearTimeout(helloTimer)
        if (this.ws === ws) { this.ws = null; this.checkLive = null; this.closeReason = null }
        try { ws.close() } catch { /* already closed */ }
        reject(e)
      }
      const ping = (deadline: number) => {
        if (done || ws.readyState !== WebSocket.OPEN) return
        clearTimeout(pingTimer)
        ws.send(JSON.stringify({ type: 'ping', id: Date.now() }))
        if (!pongTimer) {
          const sent = Date.now()
          pongTimer = setTimeout(() => {
            connLog('ping-timeout', { waited_ms: Date.now() - sent })
            finish(new Error('Krewd stopped answering'))
          }, deadline)
        }
        pingTimer = setTimeout(() => ping(PONG_TIMEOUT_MS), document.visibilityState === 'visible' ? PING_VISIBLE_MS : PING_HIDDEN_MS)
      }
      this.api.bearer().then((token) => {
        if (done) return
        const t0 = Date.now()
        ws = new WebSocket(`${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/api/live`)
        this.ws = ws
        this.closeReason = null
        helloTimer = setTimeout(() => finish(new Error('Krewd did not answer in time')), HELLO_TIMEOUT_MS)
        ws.onopen = () => ws.send(JSON.stringify({ type: 'hello', token, after: this.lastSeq }))
        ws.onmessage = (m) => {
          this.lastHeard = Date.now()
          let msg: any
          try { msg = JSON.parse(String(m.data)) } catch { return }
          if (msg.type === 'ready') {
            clearTimeout(helloTimer)
            onReady()
            connLog('live', { took_ms: Date.now() - t0 })
            this.checkLive = (deadline: number) => ping(deadline)
            this.online('live')
            this.answered(String(msg.version ?? ''))
            pingTimer = setTimeout(() => ping(PONG_TIMEOUT_MS), PING_VISIBLE_MS)
          } else if (msg.type === 'events') {
            ;(msg.events as KrewdEvent[]).forEach((e) => this.handle(e))
            this.lastSeq = Math.max(this.lastSeq, msg.last_seq ?? 0)
          } else if (msg.type === 'restarting') {
            connLog('restarting', {})
            this.set({ restartingSince: Date.now(), back: null })
          } else if (msg.type === 'pong') {
            clearTimeout(pongTimer)
            pongTimer = undefined
          } else if (msg.type === 'error') {
            finish(new ApiError(msg.status ?? 0, msg.detail ?? 'Krewd refused the connection'))
          }
        }
        ws.onerror = () => { /* onclose follows with the code */ }
        ws.onclose = (ev) => {
          const why = this.ws === ws ? this.closeReason : null
          connLog('closed', { code: ev.code, why })
          finish(why ? new Kicked() : new Error(ev.code === 1006 || ev.code === 1001 ? 'Cannot reach Krewd' : `The connection closed (${ev.code})`))
        }
      }, (e) => finish(e as Error))
    })
  }

  /** Ends the live connection on purpose; the loop connects again at once. */
  private closeLive(why: string) {
    if (!this.ws) return
    this.closeReason = why
    try { this.ws.close() } catch { /* already closed */ }
  }

  /** An older server without /api/live: the long poll it knows. */
  private async pollOnce(onAnswer: () => void) {
    this.poll = new AbortController()
    const r = await this.api.call<{ events: KrewdEvent[]; last_seq: number }>('GET', `/api/events?after=${this.lastSeq}&wait=25`,
      { timeoutMs: 40_000, signal: this.poll.signal, retry: false })
    onAnswer()
    this.online('poll')
    r.events.forEach((e) => this.handle(e))
    this.lastSeq = Math.max(this.lastSeq, r.last_seq)
  }

  /** Everything at once (/api/snapshot); an older server gets the lists one call each. */
  private async loadAll() {
    let snap: Snapshot
    try {
      snap = await this.api.call<Snapshot>('GET', '/api/snapshot', { timeoutMs: 15_000 })
      this.useLive = true
    } catch (e) {
      if (!(e instanceof ApiError && e.status === 404)) throw e
      this.useLive = false
      snap = await this.loadOneByOne()
    }
    this.lastSeq = snap.last_seq
    this.liveTasks.clear()
    for (const s of snap.sessions) if (isBusy(s)) this.liveTask(s)
    this.set({
      engines: snap.engines, workdir: snap.workdir, sessions: sortSessions(snap.sessions), approvals: snap.approvals, needs: snap.needs,
      proposals: snap.proposals, secrets: snap.secrets.filter((x) => x.status === 'pending'), asks: snap.asks.filter((x) => x.status === 'pending'),
      routines: snap.routines, reminders: snap.reminders, waits: snap.waits ?? [], prefs: snap.prefs, version: snap.version,
      board: snap.board?.board ?? null, cards: snap.board?.cards ?? [], projects: snap.projects ?? null,
    })
    this.pushLive()
    if (this.state.chat) await this.loadChat(this.state.chat.id)
  }

  private async loadOneByOne(): Promise<Snapshot> {
    const st = await this.api.call<{ last_seq: number; engines: EngineInfo[]; workdir: string }>('GET', '/api/state')
    const [sessions, approvals, needs, proposals, secrets, asks, routines, reminders, prefs, health] = await Promise.all([
      this.api.call<Session[]>('GET', '/api/sessions'),
      this.api.call<Approval[]>('GET', '/api/approvals?status=pending'),
      this.api.call<NeedItem[]>('GET', '/api/needs'),
      this.api.call<Proposal[]>('GET', '/api/proposals?status=pending'),
      this.api.call<SecretAsk[]>('GET', '/api/secrets'),
      this.api.call<Ask[]>('GET', '/api/asks').catch(() => [] as Ask[]),
      this.api.call<Routine[]>('GET', '/api/routines'),
      this.api.call<Reminder[]>('GET', '/api/reminders').catch(() => [] as Reminder[]),
      this.api.call<Record<string, any>>('GET', '/api/prefs'),
      this.api.call<{ version: string }>('GET', '/api/health', { auth: false }),
    ])
    return { ...st, sessions, approvals, needs, proposals, secrets, asks, routines, reminders, prefs, version: health.version }
  }

  /** The lists this browser kept from last time, shown at once while the first connection is made. */
  private async restoreCache() {
    const kept = await readState<CachedState>()
    if (!kept || kept.device !== this.state.device?.id || this.state.phase !== 'loading') return
    for (const s of kept.sessions) if (isBusy(s)) this.liveTask(s)
    this.set({
      phase: 'ready', engines: kept.engines, workdir: kept.workdir, sessions: sortSessions(kept.sessions), needs: kept.needs,
      routines: kept.routines, reminders: kept.reminders, prefs: kept.prefs, version: kept.version,
      board: kept.board ?? null, cards: kept.cards ?? [], projects: kept.projects ?? null,
    })
    this.pushLive()
    connLog('restored', { sessions: kept.sessions.length, saved: kept.saved })
    if (this.state.chat) void this.loadChat(this.state.chat.id)
  }

  /** Keeps the lists for the next load, a few seconds after they last changed. */
  private saveCacheSoon() {
    clearTimeout(this.cacheTimer)
    this.cacheTimer = setTimeout(() => {
      const s = this.state
      if (s.phase !== 'ready' || !s.device) return
      const kept: CachedState = {
        device: s.device.id, saved: new Date().toISOString(), engines: s.engines, workdir: s.workdir, sessions: s.sessions,
        needs: s.needs, routines: s.routines, reminders: s.reminders, prefs: s.prefs, version: s.version, board: s.board, cards: s.cards, projects: s.projects,
      }
      void saveState(kept)
    }, 3000)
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
    this.liveTasks.forEach((t, id) => {
      const pending = (x: { session_id: string; status: string }) => x.session_id === id && x.status === 'pending'
      const approval = this.state.approvals.find(pending)
      const reason = approval ? `Needs your OK: ${approval.tool?.title ?? 'a tool'}`
        : this.state.asks.find(pending)?.question || this.state.secrets.find(pending)?.reason
      live[id] = { activity: reason || t.activity, since: t.since, kind: reason || t.waiting ? 'needs' : t.kind, steps: t.tools.size }
    })
    this.set({ live })
  }

  private handle(e: KrewdEvent) {
    const sid = e.session_id
    const p = e.payload ?? {}
    const t = this.liveTasks.get(sid)
    switch (e.kind) {
      case 'session': {
        const s = p as Session
        this.set((st) => ({ sessions: sortSessions(upsert(st.sessions, s)), archived: followArchived(st.archived, s) }))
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
        // The activity line; the picture-in-picture follows the session's browser_view.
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
      case 'reminder':
        if (p.deleted) this.set((st) => ({ reminders: st.reminders.filter((r) => r.id !== p.id) }))
        else this.set((st) => ({ reminders: sortReminders(upsert(st.reminders, p as Reminder)) }))
        break
      case 'waits':
        this.set({ waits: p.waits as Wait[] })
        break
      case 'projects':
        this.set({ projects: p.projects as Project[] })
        break
      case 'board':
        this.set({ board: p as Board })
        break
      case 'card':
        if (p.deleted) this.set((st) => ({ cards: st.cards.filter((c) => c.id !== p.id) }))
        else this.keepCard(p as BoardCard)
        break
      case 'prompts':
        // Saved prompts changed on another phone or browser (or here): the server's list, newest first.
        if (Array.isArray(p.prompts)) this.set((st) => ({ prefs: { ...st.prefs, saved_prompts: p.prompts } }))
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
        if (t) { t.waiting = ask.status === 'pending'; t.activity = t.waiting ? (ask.command ? 'Needs you: a secret for a command' : `Needs you: sign in on ${ask.site ?? 'a site'}`) : 'Continuing'; this.pushLive() }
        break
      }
      case 'ask': {
        const q = p as Ask
        this.set((st) => ({ asks: [...st.asks.filter((x) => x.id !== q.id), ...(q.status === 'pending' ? [q] : [])] }))
        if (t) { t.waiting = q.status === 'pending'; t.activity = t.waiting ? (q.kind === 'location' ? 'Needs you: share your location' : `Needs your answer: ${q.question}`) : 'Continuing'; this.pushLive() }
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
        this.chatEvents.push(e)
        this.saveChatSoon(chat.id)
        this.set({ chat: { ...chat, items: this.timeline.snapshot() } })
        this.dropDelivered()
      }
      this.markSeen() // also when only the chat's row changed (the end of a turn makes it unread)
    }
  }

  private chatGone(id: string) {
    void forgetChat(id)
    this.liveTasks.delete(id)
    if (this.state.edits[id]) this.endEdit(id)
    this.set((st) => ({ sessions: st.sessions.filter((s) => s.id !== id), outbox: st.outbox.filter((m) => m.sessionId !== id) }))
    this.pushLive()
  }

  // the open chat

  async openChat(id: string | null) {
    if (this.state.chat?.id === id) return
    this.timeline = null
    this.pending = []
    this.chatEvents = []
    if (!id) {
      this.set({ chat: null })
      return
    }
    this.set({ chat: { id, items: [], loading: true } })
    if (this.state.phase === 'ready') await this.loadChat(id)
  }

  /**
   * The open chat's timeline: first the copy kept in this browser (shown at once), then only the events after it from
   * the server (the whole chat when there is no copy), a page at a time. Without the server the copy stays on screen.
   */
  private async loadChat(id: string) {
    const timeline = new Timeline()
    const kept = await readChat(id)
    if (this.state.chat?.id !== id) return
    const events: KrewdEvent[] = kept?.events.slice() ?? []
    if (kept) {
      events.forEach((e) => timeline.apply(e))
      this.timeline = timeline
      this.chatEvents = events
      this.set({ chat: { id, items: timeline.snapshot(), loading: false } })
    }
    try {
      let after = kept?.lastSeq ?? 0
      for (let page = 0; page < 20; page++) {
        const r = await this.api.call<{ events: KrewdEvent[]; last_seq: number }>('GET', `/api/sessions/${id}/events?after=${after}&limit=5000`)
        r.events.forEach((e) => { if (timeline.apply(e)) events.push(e) })
        if (r.events.length < 5000) break
        after = r.last_seq
      }
    } catch (e) {
      if (this.state.chat?.id !== id) return
      if (kept) return // the copy stays; the live connection brings what is new once it is back
      this.set({ chat: { id, items: [], loading: false, error: (e as Error).message } })
      return
    }
    if (this.state.chat?.id !== id) return
    this.pending.forEach((e) => { if (e.session_id === id && timeline.apply(e)) events.push(e) })
    this.pending = []
    this.timeline = timeline
    this.chatEvents = events
    this.set({ chat: { id, items: timeline.snapshot(), loading: false, fresh: true } })
    this.saveChatSoon(id)
    this.dropDelivered()
    this.markSeen()
  }

  private saveChatSoon(id: string) {
    clearTimeout(this.chatSaveTimer)
    this.chatSaveTimer = setTimeout(() => {
      if (this.state.chat?.id !== id || !this.timeline) return
      void saveChat(id, { events: this.chatEvents, lastSeq: this.timeline.lastSeq })
    }, 2000)
  }

  /** The open chat is on screen: tell the server it was seen up to the newest event (the unread dot goes, everywhere). */
  markSeen() {
    const chat = this.state.chat
    if (!chat || !this.timeline || document.visibilityState !== 'visible' || !(isTouch() || document.hasFocus())) return // a phone shows one page: seen is on screen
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
  send(sessionId: string, text: string, attachments: Upload[], chats: ChatRef[], delivery: string | null, notes: Note[] = [], when: string | null = null) {
    const msg: OutboxMsg = { clientId: crypto.randomUUID(), sessionId, text, attachments, chats, notes, delivery, when, state: 'sending', created: Date.now() }
    this.set((st) => ({ outbox: [...st.outbox, msg] }))
    this.flush()
  }

  // margin notes: replies to parts of an agent's message, sent together with the next message

  /** Adds a note on [quote] (where it is: [ref]); the same part twice is one note. Returns its number, from 1. */
  addNote(sessionId: string, quote: string, ref: string | null): number | null {
    const now = this.state.notes[sessionId] ?? []
    const text = quote.trim().slice(0, MAX_QUOTE)
    if (!text) return null
    const known = now.findIndex((n) => n.quote === text && (n.ref ?? null) === ref)
    if (known >= 0) return known + 1
    if (now.length >= MAX_NOTES) {
      this.toast(`Up to ${MAX_NOTES} notes per message`)
      return null
    }
    this.setNotes(sessionId, [...now, { quote: text, note: '', ref }])
    return now.length + 1
  }

  /** Puts a taken-back message's notes in front of the ones waiting; two on the same part become one, both texts kept. */
  returnNotes(sessionId: string, back: Note[]) {
    if (!back.length) return
    const same = (a: Note, b: Note) => a.quote === b.quote && (a.ref ?? null) === (b.ref ?? null)
    const now = this.state.notes[sessionId] ?? []
    const merged = [
      ...back.map((b) => ({ ...b, note: [b.note, now.find((n) => same(n, b))?.note].filter(Boolean).join('\n') })),
      ...now.filter((n) => !back.some((b) => same(n, b))),
    ]
    if (merged.length > MAX_NOTES) this.toast(`Up to ${MAX_NOTES} notes per message: remove ${merged.length - MAX_NOTES} before sending`)
    this.setNotes(sessionId, merged)
  }

  // editing a queued message in its place (docs/api.md, hold): Krewd keeps it from the agent until it is saved or cancelled

  /** Opens a queued message for editing: its content becomes the chat's edit draft; the chat's own draft stays. */
  async startEdit(sessionId: string, item: UserItem) {
    if (!item.messageId || this.state.edits[sessionId]) return
    const held = await this.act('Opening the message', () => this.api.call('POST', `/api/sessions/${sessionId}/messages/${item.messageId}/hold`, { retry: false }))
    if (held) this.openEdit(sessionId, item.messageId, item)
  }

  private openEdit(sessionId: string, messageId: string, m: Pick<UserItem, 'text' | 'attachments' | 'tabs' | 'chats' | 'notes'>) {
    const back = incoming(m.text, m.attachments, m.chats, m.notes.map((n) => n.note ?? ''), () => crypto.randomUUID())
    // A file it already has goes back by its path, which is how the server knows it.
    const uploads = m.attachments.map((f, i) => ({ id: f.path, name: f.name, size: f.size ?? 0, mime: f.mime, key: back.keys[i] }))
    saveDraft(editKey(sessionId), { text: back.text, uploads, chats: m.chats })
    this.setNotes(editKey(sessionId), m.notes.map((n, i) => ({ ...n, note: back.notes[i] })))
    this.set((st) => ({ edits: { ...st.edits, [sessionId]: { messageId, tabs: m.tabs } } }))
  }

  removeEditTab(sessionId: string, tabId: string) {
    const edit = this.state.edits[sessionId]
    if (edit) this.set((st) => ({ edits: { ...st.edits, [sessionId]: { ...edit, tabs: edit.tabs.filter((t) => t.id !== tabId) } } }))
  }

  /** The edit is over in this browser (saved, cancelled, or the message has gone). */
  endEdit(sessionId: string) {
    this.set((st) => { const edits = { ...st.edits }; delete edits[sessionId]; return { edits } })
    this.setNotes(editKey(sessionId), [])
    clearDraft(editKey(sessionId))
  }

  /** Saves through the outbox, so a dropped connection loses nothing. [steer]: its turn has gone; send it now. */
  saveEdit(sessionId: string, text: string, attachments: Upload[], chats: ChatRef[], notes: Note[], steer: boolean) {
    const edit = this.state.edits[sessionId]
    if (!edit) return
    const msg: OutboxMsg = { clientId: crypto.randomUUID(), sessionId, text, attachments, chats, notes, edits: edit.messageId, tabs: edit.tabs,
      delivery: steer ? 'steer' : null, state: 'sending', created: Date.now() }
    this.set((st) => ({ outbox: [...st.outbox, msg] }))
    this.endEdit(sessionId)
    this.flush()
  }

  /** Leaves the message as it was, waiting again; false when Krewd could not be told (the edit then stays open). */
  async cancelEdit(sessionId: string, steer: boolean): Promise<boolean> {
    const edit = this.state.edits[sessionId]
    if (!edit) return true
    const ok = await this.act('Cancelling the edit', () => this.api.call('POST', `/api/sessions/${sessionId}/messages/${edit.messageId}/release`, { body: steer ? { delivery: 'steer' } : {}, retry: false }))
    if (ok) this.endEdit(sessionId)
    return !!ok
  }

  /** Undo of Remove. */
  async restoreMessage(sessionId: string, messageId: string): Promise<boolean> {
    return !!await this.act('Putting it back', () => this.api.call('POST', `/api/sessions/${sessionId}/messages/${messageId}/restore`, { retry: false }))
  }

  setNoteText(sessionId: string, index: number, note: string) {
    this.setNotes(sessionId, (this.state.notes[sessionId] ?? []).map((n, i) => (i === index ? { ...n, note } : n)))
  }

  /** Folds a chat's picture-in-picture into a tab at its edge. The task keeps running. */
  foldPip(sessionId: string, side: Side, y: number) {
    this.set((st) => {
      const view = st.sessions.find((x) => x.id === sessionId)?.browser_view
      return view ? { pipFolds: { ...st.pipFolds, [sessionId]: { key: view.key, side, y } } } : {}
    })
  }

  /** A tap on that tab: the live view is back. */
  unfoldPip(sessionId: string) {
    this.set((st) => {
      const pipFolds = { ...st.pipFolds }
      delete pipFolds[sessionId]
      return { pipFolds }
    })
  }

  /** The live view found the tab closed: its picture-in-picture goes (the server clears the chat's view too). */
  pipGone(tabId: string) {
    this.set((st) => (st.goneTabs.includes(tabId) ? {} : { goneTabs: [...st.goneTabs, tabId] }))
  }

  removeNote(sessionId: string, index: number) {
    this.setNotes(sessionId, (this.state.notes[sessionId] ?? []).filter((_, i) => i !== index))
  }

  setNotes(sessionId: string, notes: Note[]) {
    this.set((st) => {
      const all = { ...st.notes }
      if (notes.length) all[sessionId] = notes
      else delete all[sessionId]
      return { notes: all }
    })
  }

  resend(clientId: string) {
    this.set((st) => ({ outbox: st.outbox.map((m) => (m.clientId === clientId ? { ...m, state: 'sending', error: undefined } : m)) }))
    this.flush()
  }

  discard(clientId: string) {
    this.set((st) => ({ outbox: st.outbox.filter((m) => m.clientId !== clientId) }))
  }

  private async flush() {
    if (this.flushing || this.state.phase !== 'ready' || this.state.connection.kind !== 'online') return
    this.flushing = true
    try {
      for (let attempt = 0; ; ) {
        const next = this.state.outbox.find((m) => m.state === 'sending')
        if (!next) return
        try {
          await this.api.call(next.edits ? 'PUT' : 'POST', `/api/sessions/${next.sessionId}/messages${next.edits ? `/${next.edits}` : ''}`, {
            body: {
              text: next.text, attachments: next.attachments.map((a) => a.id), chats: next.chats.map((c) => ({ id: c.id })),
              client_id: next.clientId, ...(next.tabs?.length ? { tabs: next.tabs } : {}), ...(next.delivery ? { delivery: next.delivery } : {}), ...(next.when ? { when: next.when } : {}),
              ...(next.notes?.length ? { notes: next.notes.map((n) => ({ quote: n.quote, note: (n.note ?? '').trim(), ref: n.ref ?? null })) } : {}),
            },
            retry: false, timeoutMs: 30_000,
          })
          attempt = 0
          // An edit's row shows the new text until the message's own event does.
          if (next.edits) setTimeout(() => this.discard(next.clientId), 2000)
          // Gone once the chat shows it (its user event carries the client id), or now if that chat is not open.
          if (!next.edits && (this.state.chat?.id !== next.sessionId || this.timeline?.clientIds.has(next.clientId))) this.discard(next.clientId)
          else this.set((st) => ({ outbox: st.outbox.map((m) => (m.clientId === next.clientId ? { ...m, state: 'stored' as const } : m)) }))
        } catch (e) {
          if (e instanceof ApiError && e.refusal && next.edits) {
            this.discard(next.clientId)
            this.toast(e.message, { error: true })
            // Back into the edit; when the message itself is gone, the chat takes its words from there (Chat.tsx).
            if (!this.state.edits[next.sessionId]) this.openEdit(next.sessionId, next.edits, {
              text: next.text, attachments: next.attachments.map((a) => ({ name: a.name, path: a.id, size: a.size, mime: a.mime ?? undefined })),
              tabs: next.tabs ?? [], chats: next.chats, notes: next.notes ?? [] })
            continue
          }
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
    if (s) this.set((st) => ({ sessions: sortSessions(upsert(st.sessions, s)), archived: followArchived(st.archived, s) }))
    return s
  }

  /** The archived chats from the server. */
  async loadArchived() {
    try {
      const list = await this.api.call<Session[]>('GET', '/api/sessions?archived=true')
      this.set({ archived: list })
    } catch { /* the list's link and the page try again next time */ }
  }

  unarchive(id: string) {
    return this.patchSession(id, { archived: false })
  }

  /** Chats deleted on the server (old ones, archived ones): out of every list here. */
  chatsDeleted(ids: string[]) {
    const gone = new Set(ids)
    this.set((st) => ({ sessions: st.sessions.filter((x) => !gone.has(x.id)), archived: st.archived?.filter((x) => !gone.has(x.id)) ?? null }))
    if (this.state.chat && gone.has(this.state.chat.id)) this.openChat(null)
  }

  /** Deletes these chats if they are still archived and not working; the ids deleted, or undefined on an error. */
  async deleteArchived(ids: string[]): Promise<string[] | undefined> {
    const r = await this.act('Deleting archived chats', () => this.api.call<{ deleted: string[] }>('POST', '/api/sessions/archived/delete', { body: { ids }, retry: false, timeoutMs: 120_000 }))
    if (r) this.chatsDeleted(r.deleted)
    return r?.deleted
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

  // projects (docs/api.md, Projects)

  setFold(key: string, to: 'open' | 'all' | null) {
    this.set((st) => { const { [key]: _, ...folds } = st.folds; return { folds: to ? { ...folds, [key]: to } : folds } })
  }

  /** Points out a row on Home: a project's or a chat's. */
  flash(id: string) {
    const seq = (this.state.flash?.seq ?? 0) + 1
    this.set({ flash: { id, seq } })
    setTimeout(() => this.set((st) => (st.flash?.seq === seq ? { flash: null } : {})), 1500)
  }

  /** Puts a chat in a project, a known one or a new one by its name, or takes it out (null). With Undo. */
  async moveToProject(id: string, to: Project | string | null) {
    const chat = [...this.state.sessions, ...(this.state.archived ?? [])].find((s) => s.id === id)
    if (!chat) return
    const known = this.state.projects ?? []
    const before = projectOf(chat, known)
    const change = (body: Record<string, unknown>) =>
      this.act('Moving the chat', () => this.api.call<Session>('PATCH', `/api/sessions/${id}`, { body })).then(this.gotSession)
    const moved = await change(typeof to === 'string' ? { project: to } : { project_id: to?.id ?? null })
    if (!moved) return
    const now = moved.project_id ?? null
    const made = !!now && !known.some((p) => p.id === now)
    const name = typeof to === 'string' ? known.find((p) => p.id === now)?.name ?? to : to?.name
    // The list comes with an event of its own, maybe after this answer.
    if (made) this.set((st) => (st.projects?.some((p) => p.id === now) ? {} : { projects: [{ id: now, name: name! }, ...(st.projects ?? [])] }))
    if (now) this.flash(now)
    this.toast(now ? `Moved to ${name}` : before ? `Taken out of ${before.name}` : 'Taken out', {
      action: {
        label: 'Undo',
        run: async () => {
          if (await change({ project_id: before?.id ?? null }) && made) {
            await this.act('Undo', () => this.api.call('DELETE', `/api/projects/${now}?unused=true`))
          }
        },
      },
    })
  }

  async renameProject(project: Project, name: string) {
    const rename = async (to: string) => {
      const p = await this.act('Renaming the project', () => this.api.call<Project>('PATCH', `/api/projects/${project.id}`, { body: { name: to } }))
      if (p) this.set((st) => ({ projects: st.projects?.map((x) => (x.id === p.id ? p : x)) ?? null }))
      return p
    }
    const p = await rename(name)
    if (!p) return
    this.flash(p.id)
    this.toast(`Renamed to ${p.name}`, { action: { label: 'Undo', run: () => void rename(project.name) } })
  }

  /** Its chats stay and go back to the normal list; Undo puts them in it again. */
  async deleteProject(project: Project) {
    const gone = await this.act('Deleting the project', () => this.api.call('DELETE', `/api/projects/${project.id}`))
    if (!gone) return
    this.set((st) => ({ projects: st.projects?.filter((p) => p.id !== project.id) ?? null }))
    this.toast(`${project.name} deleted, its chats are back in the list`, {
      action: { label: 'Undo', run: () => void this.act('Undo', () => this.api.call('POST', `/api/projects/${project.id}/restore`, { body: {} })) },
    })
  }

  /** Deleted after a short Undo; the server deletes it for good. */
  deleteSession(id: string) {
    const { sessions, archived } = this.state
    let undone = false
    this.set((st) => ({ sessions: st.sessions.filter((s) => s.id !== id), archived: st.archived?.filter((s) => s.id !== id) ?? null }))
    if (this.state.chat?.id === id) this.openChat(null)
    this.toast('Chat deleted', { action: { label: 'Undo', run: () => { undone = true; this.set({ sessions, archived }) } } })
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

  /** Takes a queued message back; false when it could not be (it has been sent already). */
  async withdraw(sessionId: string, messageId: string): Promise<boolean> {
    return !!await this.act('Taking it back', () => this.api.call('POST', `/api/sessions/${sessionId}/messages/${messageId}/withdraw`, { retry: false }))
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

  /**
   * Fills a sign-in request: this browser's Touch ID confirms this exact body, then Krewd types the values into the
   * page and submits it. The values go only into this one request. Null when it worked, else what went wrong.
   */
  async fillSecret(ask: SecretAsk, values: Record<string, string>): Promise<string | null> {
    const path = `/api/secrets/${ask.id}/fill`
    const body = JSON.stringify({ values })
    try {
      const presence = await this.api.presence('POST', path, body, `Sign in on ${ask.site ?? 'the site'}`)
      const result = await this.api.call<SecretAsk>('POST', path, {
        raw: body, headers: { 'Content-Type': 'application/json', 'X-Krewd-Presence': presence }, retry: false, timeoutMs: 45_000,
      })
      this.set((st) => ({ secrets: st.secrets.filter((x) => x.id !== ask.id) }))
      return result.status === 'filled' ? null : result.error || `Not filled: ${result.status}`
    } catch (e: any) {
      if (e?.name === 'NotAllowedError') return `${presenceName} was cancelled`
      return e?.message ?? 'Could not send it'
    }
  }

  /** Answers an agent's question; the answer goes back to the agent and stays in the chat. Null when it worked. */
  async answerAsk(ask: Ask, answer: string | { location: SharedLocation } | { phone: string }): Promise<string | null> {
    try {
      const body = typeof answer === 'string' ? { text: answer } : answer
      await this.api.call<Ask>('POST', `/api/asks/${ask.id}/answer`, { body, retry: false })
      this.set((st) => ({ asks: st.asks.filter((x) => x.id !== ask.id) }))
      return null
    } catch (e: any) {
      return e?.message ?? 'Could not send it'
    }
  }

  cancelAsk(ask: Ask) {
    return this.act('Declining', () => this.api.call('POST', `/api/asks/${ask.id}/cancel`))
  }

  cancelSecret(ask: SecretAsk) {
    return this.act('Cancelling', () => this.api.call('POST', `/api/secrets/${ask.id}/cancel`))
  }

  /** Saved prompts for a new task live on the server (shared with the phone): add one at the top, or remove one. */
  async savePrompt(text: string) {
    const r = await this.act('Saving the prompt', () => this.api.call<{ prompts: string[] }>('POST', '/api/prompts', { body: { text } }))
    if (r) { this.set((st) => ({ prefs: { ...st.prefs, saved_prompts: r.prompts } })); this.toast('Saved the prompt') }
  }

  async removePrompt(text: string) {
    const r = await this.act('Removing the prompt', () => this.api.call<{ prompts: string[] }>('POST', '/api/prompts/remove', { body: { text } }))
    if (r) { this.set((st) => ({ prefs: { ...st.prefs, saved_prompts: r.prompts } })); this.toast('Removed the saved prompt') }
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

  /** One change on the server; a failure is shown as a message (what: the action, "Closing the tab"), then undefined. */
  request(what: string, method: string, path: string, body?: unknown): Promise<any> {
    return this.act(what, () => this.api.call(method, path, { body: body ?? {}, retry: false, timeoutMs: 30_000 }))
  }

  /**
   * A change to a routine (create, edit, notes, skip, pause, delete): the server's answer replaces the routine in the
   * list. A refusal (a bad schedule) is shown as a message; undefined then.
   */
  async routineCall(what: string, method: string, path: string, body?: unknown): Promise<any> {
    const r = await this.request(what, method, path, body)
    if (r && typeof r === 'object' && typeof (r as any).id === 'string' && typeof (r as any).title === 'string' && 'triggers' in (r as any)) {
      this.set((st) => ({ routines: upsert(st.routines, r as Routine) }))
    }
    return r
  }

  /** A change to a reminder (create, edit, run its agent): the server's answer replaces it in the list. */
  async reminderCall(what: string, method: string, path: string, body?: unknown): Promise<Reminder | undefined> {
    const r = await this.request(what, method, path, body)
    if (r && typeof r === 'object' && typeof (r as any).id === 'string' && typeof (r as any).due_at === 'string') {
      this.set((st) => ({ reminders: sortReminders(upsert(st.reminders, r as Reminder)) }))
      return r as Reminder
    }
    return undefined
  }

  // the task board (docs/api.md, Task board)

  /** A card as the server sent it; an older answer that comes late changes nothing. */
  private keepCard(card: BoardCard) {
    this.set((st) => {
      const known = st.cards.find((c) => c.id === card.id)
      return known && Date.parse(known.updated_at) > Date.parse(card.updated_at) ? {} : { cards: upsert(st.cards, card) }
    })
  }

  private async cardCall(what: string, method: string, path: string, body?: unknown): Promise<BoardCard | undefined> {
    const card = await this.act(what, () => this.api.call<BoardCard>(method, `/api/board/cards${path}`, { body: body ?? {}, retry: false, timeoutMs: STOP_TIMEOUT_MS }))
    if (card) this.keepCard(card)
    return card
  }

  /** The memory at the top of the board: asked while it is on screen. */
  async loadBoardResources() {
    try {
      this.set({ boardResources: await this.api.call<BoardResources>('GET', '/api/board/resources', { retry: false }) })
    } catch { /* the bars keep their last numbers; asked again in a moment */ }
  }

  addCard(body: Record<string, unknown>) { return this.cardCall('Saving the card', 'POST', '', body) }
  editCard(id: string, changes: Record<string, unknown>) { return this.cardCall('Changing the card', 'PATCH', `/${id}`, changes) }
  pauseCard(id: string) { return this.cardCall('Pausing the card', 'POST', `/${id}/pause`) }
  approveCard(id: string) { return this.cardCall('The prompt', 'POST', `/${id}/approve`) }
  replyCard(id: string, text: string) { return this.cardCall('Sending it to the manager', 'POST', `/${id}/reply`, { text }) }

  /** Moves a card at once on screen; when the server refuses, it goes back. In progress is [startCard]. */
  async moveCard(id: string, stage: Stage, placed = false, before: string | null = null) {
    const was = this.state.cards.find((c) => c.id === id)
    if (!was) return
    if (was.stage !== 'progress') {
      const there = this.state.cards.filter((c) => c.stage === stage && c.id !== id).sort((a, b) => a.position - b.position)
      this.keepCard({ ...was, stage, position: positionIn(there, stage, placed, before), by_owner: placed && stage === 'assigned' })
    }
    if (!await this.cardCall('Moving the card', 'POST', `/${id}/move`, { stage, placed, before })) this.keepCard(was)
  }

  /** Starts a card, or says why it should wait (`check`); undefined when it could not be asked. */
  async startCard(id: string, how: 'wait' | 'now' | null): Promise<StartAnswer | undefined> {
    const r = await this.act('Starting the card', () => this.api.call<StartAnswer>('POST', `/api/board/cards/${id}/start`, { body: { how }, retry: false, timeoutMs: STOP_TIMEOUT_MS }))
    if (r) this.keepCard(r.card)
    return r
  }

  /** What could stop so that a card fits; [ask]: the manager says what it would stop (it wakes for that). Throws. */
  cardStops(id: string, ask: boolean) {
    return this.api.call<StopList>('GET', `/api/board/cards/${id}/stops?ask=${ask}`, { retry: false })
  }

  /** Stops that chat, closes what it left, and starts the card if it fits then. */
  async stopFor(id: string, sessionId: string): Promise<StartAnswer | undefined> {
    const r = await this.act('Stopping it', () => this.api.call<StartAnswer>('POST', `/api/board/cards/${id}/stop-for`, { body: { session_id: sessionId }, retry: false, timeoutMs: STOP_TIMEOUT_MS }))
    if (r) this.keepCard(r.card)
    return r
  }

  /** The card leaves the board; its chat stays. */
  async deleteCard(id: string): Promise<boolean> {
    const gone = await this.act('Deleting the card', async () => { await this.api.call('DELETE', `/api/board/cards/${id}`, { retry: false }); return true })
    if (gone) this.set((st) => ({ cards: st.cards.filter((c) => c.id !== id) }))
    return !!gone
  }

  sweepBoard() { return this.act('Sweeping the board', () => this.api.call('POST', '/api/board/sweep', { body: {}, retry: false })) }

  async managerCall(what: 'compact' | 'fresh') {
    const ok = await this.act('The manager', async () => { await this.api.call('POST', `/api/board/manager/${what}`, { body: {}, retry: false, timeoutMs: STOP_TIMEOUT_MS }); return true })
    if (ok) this.toast(what === 'compact' ? 'The manager is compacting' : 'The manager starts fresh from the board')
  }

  async boardSettings(changes: Record<string, unknown>) {
    const board = await this.act('Changing the board', () => this.api.call<Board>('PATCH', '/api/board/settings', { body: changes, retry: false }))
    if (board) this.set({ board })
  }

  /** The whole board to another agent; [running]: "switch" its cards in progress too, or let them "finish". */
  async switchBoard(engine: string, running: 'switch' | 'finish') {
    const board = await this.act('Switching the board', () => this.api.call<Board>('PUT', '/api/board/engine', { body: { engine, running }, retry: false, timeoutMs: STOP_TIMEOUT_MS }))
    if (board) this.set({ board })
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
   * On an iPhone the share sheet takes it (Save to Files, Save Image, WhatsApp): opened from the home screen, Krewd
   * would be replaced by the file, with no way back.
   */
  async download(path: string, name: string) {
    await this.act(`Downloading ${name}`, async () => {
      if (IOS && await this.shareFile(path, name)) return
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

  /** False: this browser cannot share files, or it is too big to hold in memory. */
  private async shareFile(path: string, name: string): Promise<boolean> {
    if (!navigator.canShare) return false
    const res = await this.api.fetch('GET', path, { timeoutMs: 10 * 60_000 })
    if (Number(res.headers.get('content-length') ?? 0) > 300_000_000) { await res.body?.cancel(); return false }
    const blob = await res.blob()
    const file = new File([blob], name, { type: blob.type || 'application/octet-stream' })
    if (!navigator.canShare({ files: [file] })) return false
    try {
      await withTap(name, 'The file is here. Choose where it goes: Files, Photos or another app.', 'Save or share', () => navigator.share({ files: [file] }))
    } catch (e) {
      if (!(e instanceof TapCancelled) && (e as DOMException).name !== 'AbortError') throw e // closed without a pick
    }
    return true
  }
}

export const store = new Store()

export function useStore<T>(select: (s: State) => T): T {
  return useSyncExternalStore(store.subscribe, () => select(store.state))
}
