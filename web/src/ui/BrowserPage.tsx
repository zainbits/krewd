/**
 * The agents' browser (the app's BrowserScreen.kt): every open tab with a still of it and which chat is using it, and
 * a tab live (`/browser/<tab id>`): the server's screencast drawn on a canvas, with this computer's mouse, wheel and
 * keyboard (or fingers: a tap clicks, a drag scrolls, a hold right-clicks, and the keyboard button opens the phone's own)
 * going straight into the page (typed text is never kept anywhere), back, forward, reload, an address
 * field, new and closed tabs. While an agent's turn uses the tab it is view only, with Stop for that turn.
 * The picture and the input share one socket per tab (`useTabStream`, docs/api.md "A tab's socket"): frames no
 * larger than the canvas shows, each confirmed so a slow link gets a smaller picture instead of a late one, and
 * input with no request per event.
 */
import { useCallback, useEffect, useRef, useState, type MutableRefObject, type RefObject } from 'react'
import { ArrowLeft, ArrowRight, ArrowClockwise, Broom, Desktop, Keyboard, Plus, X, SquaresFour, DeviceMobile, Sparkle } from '@phosphor-icons/react'
import { ApiError } from '../lib/api'
import { canvasSize, parseTabFrame, type TabFrame } from '../lib/tabFrame'
import { store, useStore } from '../lib/store'
import { isTouch, usePhone } from '../lib/device'
import { typed } from '../lib/typing'
import { navigate } from './nav'
import { Button, IconButton, Pill } from './kit'

interface Tab { id: string; title: string; url: string; browser?: string; session_id?: string | null; agent_active?: boolean; view?: string }

function Still({ id }: { id: string }) {
  const [src, setSrc] = useState<string | null>(null)
  useEffect(() => {
    let live = true
    let last: string | null = null
    const load = async () => {
      if (document.visibilityState !== 'visible') return
      try {
        const u = await store.blobUrl(`/api/browser/tabs/${encodeURIComponent(id)}/snapshot?width=640`)
        if (!live) return URL.revokeObjectURL(u)
        if (last) URL.revokeObjectURL(last)
        last = u
        setSrc(u)
      } catch { /* a tab that is gone or gives no picture keeps its last still */ }
    }
    load()
    const t = setInterval(load, 4000)
    return () => { live = false; clearInterval(t); if (last) URL.revokeObjectURL(last) }
  }, [id])
  return src ? <img src={src} alt="" /> : <div className="muted small">No picture yet</div>
}

/** The tabs of every running browser, every 3 s while the page is open. */
function useTabs() {
  const [tabs, setTabs] = useState<Tab[] | null>(null)
  const [reason, setReason] = useState<string | null>(null)
  const load = useCallback(() => store.api.call<{ available: boolean; reason?: string; tabs: Tab[] }>('GET', '/api/browser/tabs')
    .then((r) => { setTabs(r.tabs); setReason(r.available ? null : r.reason ?? 'The browser is not running') })
    .catch((e) => setReason(e.message)), [])
  useEffect(() => {
    load()
    const t = setInterval(() => document.visibilityState === 'visible' && load(), 3000)
    return () => clearInterval(t)
  }, [load])
  return { tabs, reason, reload: load }
}

const newTab = async () => {
  const t = await store.request('Opening a tab', 'POST', '/api/browser/tabs', {})
  if (t?.id) navigate(`/browser/${t.id}`)
}

export function BrowserPage({ tab }: { tab: string | null }) {
  const { tabs, reason, reload } = useTabs()
  if (tab) return <LiveTab id={tab} tabs={tabs ?? []} reason={reason} reload={reload} />
  return <TabGrid tabs={tabs} reason={reason} reload={reload} />
}

function TabGrid({ tabs, reason, reload }: { tabs: Tab[] | null; reason: string | null; reload: () => void }) {
  const phone = usePhone()
  const sessions = useStore((s) => s.sessions)
  const [closing, setClosing] = useState<string[]>([])
  const close = async (t: Tab) => {
    setClosing((c) => [...c, t.id])
    await store.request('Closing the tab', 'DELETE', `/api/browser/tabs/${encodeURIComponent(t.id)}`)
    reload()
    setClosing((c) => c.filter((x) => x !== t.id))
  }
  // Every tab no agent's turn holds right now; the server keeps one blank tab per browser so its window stays.
  const unused = (tabs ?? []).filter((t) => !t.agent_active)
  const closeUnused = async () => {
    const n = unused.length
    if (!confirm(`Close ${n === 1 ? '1 tab' : `${n} tabs`} no agent is using right now? Tabs an agent is working in stay.`)) return
    setClosing(unused.map((t) => t.id))
    const r = await store.request('Closing unused tabs', 'POST', '/api/browser/tabs/close-unused', { keep: [] })
    if (r) store.toast(`Closed ${r.count === 1 ? '1 tab' : `${r.count} tabs`}${r.held > 0 ? ` · ${r.held} in use by an agent stayed` : ''}`)
    reload()
    setClosing([])
  }
  return (
    <div className="page">
      <div className="page-inner wide">
        <div className="routine-head browser-head">
          <h1 className="grow">Browser</h1>
          <Button icon={<Broom />} disabled={unused.length === 0 || closing.length > 0} title="Close every tab no agent is using right now" onClick={closeUnused}>
            Close unused{unused.length > 0 ? ` (${unused.length})` : ''}
          </Button>
          {phone ? <IconButton label="New tab" onClick={newTab}><Plus /></IconButton> : <Button icon={<Plus />} onClick={newTab}>New tab</Button>}
        </div>
        <p className="muted">The agents' Brave on the server. Open a tab to watch it live and use it yourself (logins, codes, a CAPTCHA).</p>
        {reason && <div className="notice error">{reason}</div>}
        <div className="tab-grid">
          {(tabs ?? []).filter((t) => !closing.includes(t.id)).map((t) => {
            const chat = sessions.find((s) => s.id === t.session_id)
            return (
              <div key={t.id} className="tab-card" onClick={() => navigate(`/browser/${t.id}`)} role="link" tabIndex={0}>
                <div className="tab-pic">
                  <Still id={t.id} />
                  {t.agent_active && <span className="live-tag"><span className="dot" />AGENT</span>}
                  <IconButton size="s" className="tab-close" label={t.agent_active ? 'An agent is using this tab' : 'Close the tab'} disabled={t.agent_active}
                    onClick={(e) => { e.stopPropagation(); void close(t) }}><X /></IconButton>
                </div>
                <div className="title-s ellipsis">{t.title || t.url}</div>
                <div className="small muted ellipsis">{t.url}{t.browser && t.browser !== 'main' ? ` · ${t.browser}'s browser` : ''}</div>
                {chat && <Button variant="text" size="s" className="tab-used" title={chat.title} onClick={(e) => { e.stopPropagation(); navigate(`/chat/${chat.id}`) }}><span className="ellipsis">Used by: {chat.title}</span></Button>}
              </div>
            )
          })}
        </div>
        {tabs && tabs.length === 0 && !reason && <p className="muted">No tabs open.</p>}
      </div>
    </div>
  )
}

// ---- the live view

const MAC = /Mac|iPhone|iPad/.test(navigator.platform)
const NAMED = new Set(['Enter', 'Backspace', 'Delete', 'Tab', 'Escape', 'ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Home', 'End', 'PageUp', 'PageDown'])

/** A key press as the server's input: typed text, or a named key / shortcut with modifiers (Mac's ⌘ is Ctrl there). */
function keyEvent(e: KeyboardEvent): Record<string, unknown> | null {
  const ctrl = e.ctrlKey || (MAC && e.metaKey)
  // On a Mac, ⌥ with an arrow or Backspace moves or deletes a word, which is Ctrl on the server's Linux.
  const wordAlt = MAC && e.altKey && /^(Arrow|Backspace|Delete)/.test(e.key)
  const mods = [ctrl || wordAlt ? 'ctrl' : null, e.altKey && !MAC ? 'alt' : null, e.shiftKey ? 'shift' : null].filter(Boolean)
  if (NAMED.has(e.key)) return { type: 'key', key: e.key, modifiers: mods }
  if (e.key.length === 1) {
    if (ctrl && /^[a-z0-9]$/i.test(e.key)) return { type: 'key', key: e.key.toLowerCase(), modifiers: mods }
    if (ctrl || (!MAC && e.altKey)) return null
    return e.key === ' ' ? { type: 'key', key: 'Space', modifiers: [] } : { type: 'text', text: e.key }
  }
  return null
}

/** Reads the server's multipart JPEG stream (`--frame`, headers, Content-Length bytes) and hands on each picture. */
async function readFrames(body: ReadableStream<Uint8Array>, onFrame: (jpeg: Uint8Array<ArrayBuffer>, viewport: string) => void) {
  const reader = body.getReader()
  const latin = new TextDecoder('latin1')
  let buf = new Uint8Array(0)
  const append = (chunk: Uint8Array) => {
    const next = new Uint8Array(buf.length + chunk.length)
    next.set(buf)
    next.set(chunk, buf.length)
    buf = next
  }
  const headEnd = () => {
    for (let i = 0; i + 3 < buf.length; i++) if (buf[i] === 13 && buf[i + 1] === 10 && buf[i + 2] === 13 && buf[i + 3] === 10) return i
    return -1
  }
  for (;;) {
    const { value, done } = await reader.read()
    if (done) return
    append(value)
    for (;;) {
      const end = headEnd()
      if (end < 0) break
      const head = latin.decode(buf.subarray(0, end))
      const length = Number(/content-length:\s*(\d+)/i.exec(head)?.[1] ?? -1)
      const viewport = /x-viewport:\s*(\S+)/i.exec(head)?.[1] ?? ''
      if (length < 0) { buf = buf.slice(end + 4); continue }
      if (buf.length < end + 4 + length) break
      onFrame(buf.slice(end + 4, end + 4 + length), viewport)
      buf = buf.slice(end + 4 + length)
    }
  }
}

export const CONNECTING = 'Connecting to the tab…'

/** Input up a tab's socket while it is open. False: not open, so the caller sends a request instead. */
export interface TabLink {
  input(event: Record<string, unknown>, onResult?: (result: { ok: boolean; status?: number; detail?: string }) => void): boolean
}

/** The socket ended before it was ready: an older server without it, or no connection (the old stream tells which). */
class NoSocket extends Error {}

/** The server sends a frame or a keepalive at least every 10 s: nothing for this long is a dead link. */
const SILENT_MS = 30_000

/**
 * Streams a tab into `canvas`: reconnects after a drop, pauses while this browser tab is hidden, draws only the
 * newest frame when decoding falls behind. The status: CONNECTING before the first picture, "Reconnecting…" for the
 * first failed tries, then why it stays down ("No connection", "The browser is not running"); null while frames come.
 * `sharp`: also a full-size frame once the page is still (the Browser page, not the small picture-in-picture).
 * `link` is set while input can go up the same socket.
 */
export function useTabStream(
  id: string, canvas: RefObject<HTMLCanvasElement | null>, high: boolean, onGone: () => void,
  opts: { sharp?: boolean; link?: MutableRefObject<TabLink | null> } = {},
): string | null {
  const [status, setStatus] = useState<string | null>(CONNECTING)
  const gone = useRef(onGone)
  gone.current = onGone
  const sharp = !!opts.sharp
  const link = opts.link
  useEffect(() => {
    setStatus(CONNECTING)
    let stopped = false
    let abort: AbortController | null = null
    let socket: WebSocket | null = null
    let noSocket = false  // an older server: the multipart stream, and a request per input
    let drawing = false
    let waiting: { picture: Uint8Array<ArrayBuffer>; frame: TabFrame | null } | null = null
    let shown: { w: number; h: number } | null = null  // the viewport the canvas was sized for

    // The pixels the picture covers on this screen: the server sends frames no larger.
    const box = () => {
      const r = canvas.current?.getBoundingClientRect()
      const dpr = window.devicePixelRatio || 1
      return r && r.width > 8 && r.height > 8 ? { width: Math.round(r.width * dpr), height: Math.round(r.height * dpr) } : { width: 0, height: 0 }
    }
    const draw = async (picture: Uint8Array<ArrayBuffer>, frame: TabFrame | null) => {
      if (drawing) { waiting = { picture, frame }; return }  // only the newest frame is drawn when decoding falls behind
      drawing = true
      try {
        const pic = await createImageBitmap(new Blob([picture], { type: frame?.mime ?? 'image/jpeg' }))
        const c = canvas.current
        if (c && !stopped) {
          // The canvas keeps one size while frames come smaller (the page moves) and full size (it is still), so
          // nothing around it jumps; it grows only for a picture larger than it, and follows a new layout.
          const want = (frame && canvasSize(frame.w, frame.h)) || { width: pic.width, height: pic.height }
          const sameView = frame && shown && shown.w === frame.w && shown.h === frame.h
          const width = sameView ? Math.max(c.width, pic.width) : Math.max(want.width, pic.width)
          const height = sameView ? Math.max(c.height, pic.height) : Math.max(want.height, pic.height)
          if (c.width !== width || c.height !== height) { c.width = width; c.height = height }
          shown = frame ? { w: frame.w, h: frame.h } : null
          const ctx = c.getContext('2d')
          if (ctx) { ctx.imageSmoothingQuality = 'high'; ctx.drawImage(pic, 0, 0, c.width, c.height) }
        }
        pic.close()
        setStatus(null)
      } catch { /* a broken frame: the next one comes */ }
      // Confirmed once drawn (a frame skipped for a newer one is confirmed by that one's number): the server
      // sends the next only while few are unconfirmed, which is how it learns what the link carries.
      if (frame && socket?.readyState === WebSocket.OPEN) socket.send(JSON.stringify({ type: 'ack', n: frame.n }))
      drawing = false
      const next = waiting
      waiting = null
      if (next) void draw(next.picture, next.frame)
    }

    /** The tab's socket: resolves never, rejects when it ends (NoSocket when it never got ready). */
    const runSocket = (token: string, onReady: () => void) => new Promise<void>((_, reject) => {
      let ready = false
      let nextId = 1
      const results = new Map<number, (r: any) => void>()
      let silent: ReturnType<typeof setTimeout> | undefined
      let sizeTimer: ReturnType<typeof setTimeout> | undefined
      const ws = new WebSocket(`${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/api/browser/tabs/${encodeURIComponent(id)}/live`)
      ws.binaryType = 'arraybuffer'
      socket = ws
      const watch = new ResizeObserver(() => {
        clearTimeout(sizeTimer)
        sizeTimer = setTimeout(() => { if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ type: 'size', ...box() })) }, 250)
      })
      const end = (e: Error) => {
        clearTimeout(silent); clearTimeout(sizeTimer)
        watch.disconnect()
        if (link && link.current === mine) link.current = null
        if (socket === ws) socket = null
        try { ws.close() } catch { /* already closed */ }
        reject(e)
      }
      const heard = () => {
        clearTimeout(silent)
        silent = setTimeout(() => end(new Error('The live view went silent')), SILENT_MS)
      }
      const mine: TabLink = {
        input(event, onResult) {
          if (ws.readyState !== WebSocket.OPEN || !ready) return false
          const message: Record<string, unknown> = { type: 'input', event }
          if (onResult) { message.id = nextId; results.set(nextId++, onResult) }
          ws.send(JSON.stringify(message))
          return true
        },
      }
      heard()
      ws.onopen = () => ws.send(JSON.stringify({ type: 'hello', token, quality: high ? 'high' : 'standard', sharp, ...box() }))
      ws.onmessage = (m) => {
        heard()
        if (typeof m.data !== 'string') {
          const frame = parseTabFrame(m.data as ArrayBuffer)
          if (frame) void draw(frame.picture, frame)
          return
        }
        let msg: any
        try { msg = JSON.parse(m.data) } catch { return }
        if (msg.type === 'ready') {
          ready = true
          onReady()
          if (link) link.current = mine
          if (canvas.current) watch.observe(canvas.current)
        } else if (msg.type === 'keepalive') {
          ws.send(JSON.stringify({ type: 'alive' }))
        } else if (msg.type === 'result') {
          const done = results.get(msg.id)
          results.delete(msg.id)
          done?.(msg)
        } else if (msg.type === 'error') {
          end(new ApiError(msg.status ?? 0, msg.detail ?? 'The live view stopped'))
        }
      }
      ws.onerror = () => { /* onclose follows */ }
      ws.onclose = () => end(ready ? new Error('The live view closed') : new NoSocket())
    })

    const run = async () => {
      let fresh = false
      for (let attempt = 0; !stopped; attempt++) {
        if (document.visibilityState !== 'visible') { await new Promise((r) => setTimeout(r, 500)); continue }
        abort = new AbortController()
        try {
          if (!noSocket) {
            const token = await store.api.bearer(fresh)
            fresh = false
            try {
              await runSocket(token, () => { attempt = 0 })
            } catch (e) {
              if (!(e instanceof NoSocket) || stopped || abort.signal.aborted) throw e
              // Not even a hello: if the old stream works, this is a server older than 0.57; if not, no connection.
            }
          }
          const size = box()
          const res = await store.api.fetch('GET', `/api/browser/tabs/${encodeURIComponent(id)}/stream?quality=${high ? 'high' : 'standard'}&width=${size.width}&height=${size.height}`,
            { signal: abort.signal, timeoutMs: 24 * 3600_000, retry: false })
          attempt = 0
          noSocket = true
          await readFrames(res.body!, (jpeg) => void draw(jpeg, null))
        } catch (e) {
          if (stopped) return
          if (e instanceof ApiError && e.status === 404) { gone.current(); return }
          if (e instanceof ApiError && e.status === 401) fresh = true  // the session ran out: a new one next time
          if (!(abort.signal.aborted)) {
            const down = !(e instanceof ApiError) ? 'No connection'
              : e.status === 503 ? 'The browser is not running' : e instanceof Error ? e.message : 'The live view stopped'
            setStatus(attempt < 3 ? 'Reconnecting…' : down)
          }
        }
        if (!stopped) await new Promise((r) => setTimeout(r, Math.min(8000, 600 * 2 ** attempt)))
      }
    }
    const hide = () => { abort?.abort(); try { socket?.close() } catch { /* already closed */ } }
    const visible = () => { if (document.visibilityState !== 'visible') hide() }
    document.addEventListener('visibilitychange', visible)
    void run()
    return () => { stopped = true; hide(); document.removeEventListener('visibilitychange', visible) }
  }, [id, high, sharp, link])
  return status
}

/**
 * The phone's own keyboard, typing straight into the page: a hidden box takes what it types, and each change goes on
 * as text, Backspace or Enter (lib/typing). The box keeps a few invisible characters, so Backspace always has one to
 * take, and nothing typed stays in it for long.
 */
const BLANK = '\u200b'.repeat(12)
function PhoneKeyboard({ send, disabled }: { send: (e: Record<string, unknown>) => void; disabled: boolean }) {
  const box = useRef<HTMLTextAreaElement>(null)
  const last = useRef(BLANK)
  const composing = useRef(false)
  const [on, setOn] = useState(false)
  const fresh = () => {
    const el = box.current
    if (!el) return
    el.value = last.current = BLANK
    el.setSelectionRange(BLANK.length, BLANK.length)
  }
  const tidy = () => { if (!composing.current && (last.current.length < 6 || last.current.length > 60 || last.current.includes('\n'))) fresh() }
  const changed = () => {
    const now = box.current!.value
    const { removed, added } = typed(last.current, now)
    last.current = now
    for (let i = 0; i < removed; i++) send({ type: 'key', key: 'Backspace', modifiers: [] })
    for (const part of added.replaceAll('\u200b', '').split(/(\n)/)) {
      if (part === '\n') send({ type: 'key', key: 'Enter', modifiers: [] })
      else if (part) send({ type: 'text', text: part })
    }
    tidy()
  }
  return (
    <>
      <IconButton label={on ? 'Hide the keyboard' : 'Type into the page'} active={on} disabled={disabled}
        onMouseDown={(e) => e.preventDefault()} onClick={() => (on ? box.current?.blur() : box.current?.focus())}><Keyboard /></IconButton>
      <textarea ref={box} className="phone-keys" aria-label="Typing goes into the page" defaultValue={BLANK} autoCapitalize="off" autoCorrect="off" autoComplete="off" spellCheck={false}
        onFocus={() => { fresh(); setOn(true) }} onBlur={() => { fresh(); setOn(false) }} onInput={changed}
        onCompositionStart={() => { composing.current = true }} onCompositionEnd={() => { composing.current = false; tidy() }} />
    </>
  )
}

function LiveTab({ id, tabs, reason, reload }: { id: string; tabs: Tab[]; reason: string | null; reload: () => void }) {
  const tab = tabs.find((t) => t.id === id)
  const sessions = useStore((s) => s.sessions)
  const high = useStore((s) => !!s.prefs.browser_high_quality)
  const canvas = useRef<HTMLCanvasElement>(null)
  const [gone, setGone] = useState(false)
  const [address, setAddress] = useState('')
  const [editing, setEditing] = useState(false)
  const [blocked, setBlocked] = useState<string | null>(null)
  const viewOnly = !!tab?.agent_active
  const phone = usePhone()
  const finger = useRef<{ id: number; x: number; y: number; moved: boolean; hold?: ReturnType<typeof setTimeout> } | null>(null)
  const chat = sessions.find((s) => s.id === tab?.session_id)

  useEffect(() => { if (!editing) setAddress(tab?.url ?? '') }, [tab?.url, editing])
  useEffect(() => { setGone(false); setBlocked(null); canvas.current?.focus() }, [id])
  useEffect(() => { if (!viewOnly) setBlocked(null) }, [viewOnly])
  useEffect(() => { if (tabs.length && !tab && !reason) setGone(true) }, [tabs, tab, reason])

  const link = useRef<TabLink | null>(null)
  const status = useTabStream(id, canvas, high, () => setGone(true), { sharp: true, link })

  // Input goes up the tab's socket, where the server does it in order and merges what queues up. Without the
  // socket (an older server, or it just dropped): one request at a time, pointer moves in a row collapsed.
  const queue = useRef<Record<string, unknown>[]>([])
  const sending = useRef(false)
  const pump = useCallback(async () => {
    if (sending.current) return
    sending.current = true
    try {
      for (let e = queue.current.shift(); e; e = queue.current.shift()) {
        try {
          await store.api.call('POST', `/api/browser/tabs/${encodeURIComponent(id)}/input`, { body: e, retry: false, timeoutMs: 15_000 })
        } catch (err) {
          if (err instanceof ApiError && err.status === 409) { setBlocked(err.message); queue.current = []; reload() }
          else if (err instanceof ApiError && err.status === 404) { setGone(true); queue.current = [] }
          // a dropped pointer move is harmless: the next one carries the position
        }
      }
    } finally {
      sending.current = false
    }
  }, [id, reload])
  const send = useCallback((e: Record<string, unknown>) => {
    if (viewOnly) return
    // Moves and scrolls want no answer; the rest hear when the tab is closed or an agent has taken it.
    const quiet = e.type === 'scroll' || (e.type === 'mouse' && e.action === 'move')
    const sent = !queue.current.length && !sending.current && link.current?.input(e, quiet ? undefined : (r) => {
      if (r.ok) return
      if (r.status === 409) { setBlocked(r.detail ?? null); reload() }
      else if (r.status === 404) setGone(true)
    })
    if (sent) return
    const q = queue.current
    const last = q[q.length - 1]
    if (e.type === 'mouse' && e.action === 'move' && last?.type === 'mouse' && last.action === 'move') q[q.length - 1] = e
    else q.push(e)
    void pump()
  }, [pump, viewOnly])

  const at = (e: { clientX: number; clientY: number }) => {
    const r = canvas.current!.getBoundingClientRect()
    return { x: Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)), y: Math.min(1, Math.max(0, (e.clientY - r.top) / r.height)) }
  }
  const button = (b: number) => (b === 2 ? 'right' : b === 1 ? 'middle' : 'left')

  // Wheel and keys need non-passive listeners (to keep the page around from scrolling, and Tab from leaving).
  useEffect(() => {
    const c = canvas.current
    if (!c) return
    const wheel = (e: WheelEvent) => {
      e.preventDefault()
      const r = c.getBoundingClientRect()
      const unit = e.deltaMode === 1 ? 40 : e.deltaMode === 2 ? r.height : 1
      send({ type: 'scroll', ...at(e), dx: (e.deltaX * unit) / r.width, dy: (e.deltaY * unit) / r.height })
    }
    const key = (e: KeyboardEvent) => {
      if (e.isComposing) return
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'v') return  // the paste event brings the text
      const ev = keyEvent(e)
      if (!ev) return
      e.preventDefault()
      send(ev)
    }
    const paste = (e: ClipboardEvent) => {
      const text = e.clipboardData?.getData('text/plain')
      if (text) { e.preventDefault(); send({ type: 'text', text }) }
    }
    c.addEventListener('wheel', wheel, { passive: false })
    c.addEventListener('keydown', key)
    c.addEventListener('paste', paste)
    return () => { c.removeEventListener('wheel', wheel); c.removeEventListener('keydown', key); c.removeEventListener('paste', paste) }
  }, [send])

  const go = (e: Record<string, unknown>) => { send({ type: 'navigate', ...e }); if (isTouch()) (document.activeElement as HTMLElement | null)?.blur(); else canvas.current?.focus() }
  const openAddress = () => {
    const v = address.trim()
    if (!v) return
    // A typed address without a scheme: http for this machine and bare IPs (home devices), else https; words search.
    const local = /^(localhost|\d{1,3}(\.\d{1,3}){3})(:\d+)?(\/|$)/i.test(v)
    const url = /^[a-z][a-z0-9+.-]*:\/\//i.test(v) ? v
      : local ? `http://${v}`
      : /\s/.test(v) || !/\./.test(v) ? `https://search.brave.com/search?q=${encodeURIComponent(v)}` : `https://${v}`
    setEditing(false)
    go({ url })
  }
  // A finger: nothing is pressed in the page until it lets go without having moved (a tap), so a drag only scrolls.
  const touchDown = (e: React.PointerEvent) => {
    if (!e.isPrimary) { clearTimeout(finger.current?.hold); finger.current = null; return }
    canvas.current?.setPointerCapture(e.pointerId)
    const spot = at(e)
    const f: NonNullable<typeof finger.current> = { id: e.pointerId, x: e.clientX, y: e.clientY, moved: false }
    f.hold = setTimeout(() => {
      if (finger.current !== f || f.moved) return
      finger.current = null
      navigator.vibrate?.(10)
      for (const action of ['move', 'down', 'up']) send({ type: 'mouse', action, ...spot, button: 'right', clicks: 1 })
    }, 550)
    finger.current = f
  }
  const touchMove = (e: React.PointerEvent) => {
    const f = finger.current
    if (!f || f.id !== e.pointerId) return
    if (!f.moved && Math.hypot(e.clientX - f.x, e.clientY - f.y) < 8) return
    f.moved = true
    clearTimeout(f.hold)
    const r = canvas.current!.getBoundingClientRect()
    send({ type: 'scroll', ...at(e), dx: (f.x - e.clientX) / r.width, dy: (f.y - e.clientY) / r.height })
    f.x = e.clientX
    f.y = e.clientY
  }
  const touchUp = (e: React.PointerEvent) => {
    const f = finger.current
    if (!f || f.id !== e.pointerId) return
    clearTimeout(f.hold)
    finger.current = null
    if (!f.moved) for (const action of ['move', 'down', 'up']) send({ type: 'mouse', action, ...at(e), button: 'left', clicks: 1 })
  }
  const layout = (mode: 'vertical' | 'horizontal') =>
    store.request('Switching the layout', 'POST', `/api/browser/tabs/${encodeURIComponent(id)}/view`, { mode }).then(reload)
  const close = async () => {
    const ok = await store.request('Closing the tab', 'DELETE', `/api/browser/tabs/${encodeURIComponent(id)}`)
    if (ok) { const next = tabs.find((t) => t.id !== id); navigate(next ? `/browser/${next.id}` : '/browser', true) }
  }

  return (
    <div className="live">
      <div className="live-tabs">
        <IconButton label="All tabs" onClick={() => navigate('/browser')}><SquaresFour /></IconButton>
        {tabs.map((t) => (
          <button key={t.id} className={`live-tab${t.id === id ? ' on' : ''}`} onClick={() => navigate(`/browser/${t.id}`, true)} title={t.url}>
            {t.agent_active && <Sparkle weight="fill" className="agent-mark" />}
            <span className="ellipsis">{t.title || t.url || 'New tab'}</span>
          </button>
        ))}
        <IconButton label="New tab" onClick={newTab}><Plus /></IconButton>
      </div>
      <div className="live-bar">
        <IconButton label="Back" disabled={viewOnly} onClick={() => go({ action: 'back' })}><ArrowLeft /></IconButton>
        {!phone && <IconButton label="Forward" disabled={viewOnly} onClick={() => go({ action: 'forward' })}><ArrowRight /></IconButton>}
        <IconButton label="Reload" disabled={viewOnly} onClick={() => go({ action: 'reload' })}><ArrowClockwise /></IconButton>
        <form className="live-address grow" onSubmit={(e) => { e.preventDefault(); openAddress() }}>
          <input value={address} disabled={viewOnly} spellCheck={false} aria-label="Address"
            type="text" inputMode="url" enterKeyHint="go" autoCapitalize="off" autoCorrect="off" autoComplete="off"
            onFocus={(e) => { setEditing(true); e.target.select() }} onBlur={() => setEditing(false)}
            onKeyDown={(e) => { if (e.key === 'Escape') { setEditing(false); setAddress(tab?.url ?? ''); canvas.current?.focus() } }}
            onChange={(e) => setAddress(e.target.value)} />
        </form>
        {(phone || isTouch()) && <PhoneKeyboard send={send} disabled={viewOnly || gone} />}
        {phone && tab && (tab.view === 'vertical'
          ? <IconButton label="Use the desktop layout" disabled={viewOnly} onClick={() => layout('horizontal')}><Desktop /></IconButton>
          : <IconButton label="Lay the page out for a phone" disabled={viewOnly} onClick={() => layout('vertical')}><DeviceMobile /></IconButton>)}
        {!phone && tab?.view === 'vertical' && (
          <Pill title="The tab is laid out for the phone" onClick={() => layout('horizontal')}>
            <DeviceMobile /> Phone layout · use desktop
          </Pill>
        )}
        {!phone && <Pill title="Picture quality (high: sharper, up to 60 fps; more data)" onClick={() => store.setPref('browser_high_quality', !high)}>{high ? 'High quality' : 'Standard'}</Pill>}
        <IconButton label="Close the tab" disabled={viewOnly} onClick={close}><X /></IconButton>
      </div>
      {(viewOnly || blocked) && (
        <div className="notice live-note">
          <span className="grow">{chat ? `${chat.title}: the agent is using this tab, so you can only watch until its turn ends.` : blocked ?? 'An agent is using this tab: view only until its turn ends.'}</span>
          {chat && <Button size="s" variant="text" onClick={() => navigate(`/chat/${chat.id}`)}>Open the chat</Button>}
          {chat && <Button size="s" onClick={() => store.stop(chat.id)}>Stop the turn</Button>}
        </div>
      )}
      <div className="live-stage">
        {gone ? (
          <div className="center-empty"><p className="muted">This tab is closed.</p><Button onClick={() => navigate('/browser', true)}>All tabs</Button></div>
        ) : (
          <>
            <canvas
              ref={canvas} className={`live-canvas${viewOnly ? ' view-only' : ''}`} tabIndex={0} width={1280} height={720}
              aria-label={`Live view of ${tab?.title ?? 'the tab'}; click to use it, then type`}
              onContextMenu={(e) => e.preventDefault()}
              onMouseDown={(e) => { if (isTouch()) e.preventDefault() }} // a tap leaves the phone's keyboard as it is
              onPointerDown={(e) => {
                if (e.pointerType === 'touch') return touchDown(e)
                canvas.current?.focus()
                if (e.pointerType === 'mouse' || e.isPrimary) {
                  canvas.current?.setPointerCapture(e.pointerId)
                  send({ type: 'mouse', action: 'down', ...at(e), button: button(e.button), clicks: e.detail >= 2 ? 2 : 1 })
                }
              }}
              onPointerUp={(e) => e.pointerType === 'touch' ? touchUp(e) : send({ type: 'mouse', action: 'up', ...at(e), button: button(e.button), clicks: e.detail >= 2 ? 2 : 1 })}
              onPointerCancel={() => { clearTimeout(finger.current?.hold); finger.current = null }}
              onPointerMove={(e) => e.pointerType === 'touch' ? touchMove(e) : send({ type: 'mouse', action: 'move', ...at(e), ...(e.buttons ? { held: true } : {}) })}
            />
            {status && <div className="live-status">{status}</div>}
          </>
        )}
      </div>
    </div>
  )
}
