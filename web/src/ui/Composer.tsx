/**
 * Writing to an agent (the app's Composer): the text on top, controls under it. Unsent text, attached files and
 * chats are kept in this browser per chat (localStorage), so leaving the chat or reloading loses nothing. Files upload
 * as soon as they are picked, dropped, pasted or taken with the camera (the + menu). Chats (@) and files sit in the
 * text where they were added, as chips and pictures (RefInput), and the agent reads them in that spot (lib/refs).
 * Enter sends, Shift+Enter is a new line; / suggests the agent's own commands. While a turn runs, a message steers
 * into it, waits for it, or interrupts it.
 */
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { ArrowUp, Paperclip, Stop, File as FileIcon, CaretDown, ArrowsInSimple, Image as ImageIcon, Plus, Camera, X } from '@phosphor-icons/react'
import type { AgentCommand, ChatRef, EngineInfo, Session } from '../lib/models'
import { store, useStore, type Upload } from '../lib/store'
import { bytes } from '../lib/format'
import { CrewFace, lookFor } from './CrewFace'
import { Button, Chip, IconButton, Menu, MenuItem, Pill, PopCard, Popover } from './kit'
import { CameraDialog } from './Camera'
import { openLightbox } from './Lightbox'
import { RefInput, type RefInputHandle } from './RefInput'
import { draftRefs, draftWords, outgoing } from '../lib/refs'

/** An upload in a draft: [key] is its place in the text (`[[file:KEY]]`), given when it is picked. */
type DraftUpload = Upload & { key: string }
interface Draft { text: string; uploads: DraftUpload[]; chats: ChatRef[] }
interface Pending { key: string; name: string; size: number; error?: string }

const draftKey = (k: string) => `krewd.draft.${k}`
const isImage = (name: string, mime?: string | null) => !!mime?.startsWith('image/') || /\.(png|jpe?g|gif|webp|avif|bmp)$/i.test(name)
/** Pictures picked in this tab, by their key in the draft: shown in the text until sent (a reload shows them as files). */
const previews = new Map<string, string>()
export function readDraft(k: string, initial = ''): Draft {
  try {
    const d = JSON.parse(localStorage.getItem(draftKey(k)) ?? 'null')
    if (d && typeof d.text === 'string') {
      // A draft from before refs sat in the text: its files and chats go at its end.
      let text: string = d.text
      const uploads: DraftUpload[] = (d.uploads ?? []).map((u: DraftUpload) => ({ ...u, key: u.key ?? u.id }))
      const chats: ChatRef[] = d.chats ?? []
      const placed = draftRefs(text)
      const missing = [...uploads.filter((u) => !placed.has(`file:${u.key}`)).map((u) => `[[file:${u.key}]]`),
        ...chats.filter((c) => !placed.has(`chat:${c.id}`)).map((c) => `[[chat:${c.id}]]`)]
      if (missing.length) text = `${text}${text && !text.endsWith(' ') ? ' ' : ''}${missing.join(' ')} `
      return { text, uploads, chats }
    }
  } catch { /* none */ }
  return { text: initial, uploads: [], chats: [] }
}
function writeDraft(k: string, d: Draft) {
  if (!d.text && !d.uploads.length && !d.chats.length) localStorage.removeItem(draftKey(k))
  else localStorage.setItem(draftKey(k), JSON.stringify(d))
}
export const clearDraft = (k: string) => localStorage.removeItem(draftKey(k))

const DELIVERY = [
  { id: 'steer', label: 'Steer', hint: 'Add it to the running turn now' },
  { id: 'queue', label: 'Queue', hint: 'Run it after this turn ends' },
  { id: 'interrupt', label: 'Interrupt', hint: 'Stop this turn, then send' },
] as const

/** A suggestion list for what was typed before the caret; [typed]: how many characters a pick replaces. */
type Suggest = { kind: 'chat'; typed: number; query: string; lead: string } | { kind: 'command'; typed: number; query: string; lead: string }

function suggestAt(before: string): Suggest | null {
  const at = /(^|\s)@([^\s@]{0,40})$/.exec(before)
  if (at) return { kind: 'chat', typed: at[2].length + 1, query: at[2].toLowerCase(), lead: '@' }
  const cmd = /(^|\n)([/$][\w:.-]{0,40})$/.exec(before)
  if (cmd) return { kind: 'command', typed: cmd[2].length, query: cmd[2].toLowerCase(), lead: cmd[2][0] }
  return null
}

export function Composer(props: {
  draftId: string
  /** The text when nothing is saved for this draft yet (a proposal's message). */
  initialText?: string
  placeholder: string
  autoFocus?: boolean
  busy?: boolean
  steering?: boolean
  commands?: AgentCommand[]
  context?: { used: number; size: number } | null
  steps?: number | null
  left?: ReactNode
  /** Shown inside the composer's glass above the text (the chat's waiting messages): one surface, no seam. */
  head?: ReactNode
  sendLabel?: string
  canSendEmpty?: boolean
  onSend: (text: string, uploads: Upload[], chats: ChatRef[], delivery: string | null) => boolean | void | Promise<boolean | void>
  onStop?: () => void
  /** Compacts the chat's context (the ring's card offers it); [compactNative]: the agent's own /compact. */
  onCompact?: () => void
  compactNative?: boolean
  excludeChat?: string
  /** Text put back into the composer (a queued message taken back to edit), each time [n] changes. */
  inject?: { text: string; n: number; replace?: boolean } | null
  /** The draft's words (without its files and chats), each time they change: a saved prompt's Save offers them. */
  onWords?: (words: string) => void
}) {
  const { draftId, busy } = props
  const [draft, setDraft] = useState<Draft>(() => readDraft(draftId, props.initialText))
  const [pending, setPending] = useState<Pending[]>([])
  const [delivery, setDelivery] = useState<string>(props.steering ? 'steer' : 'queue')
  const [deliveryOpen, setDeliveryOpen] = useState(false)
  const [contextOpen, setContextOpen] = useState(false)
  const [addOpen, setAddOpen] = useState(false)
  const [camera, setCamera] = useState(false)
  const [suggest, setSuggest] = useState<Suggest | null>(null)
  const [pick, setPick] = useState(0)
  const [sending, setSending] = useState(false)
  const [dragging, setDragging] = useState(false)
  const area = useRef<RefInputHandle>(null)
  const fileInput = useRef<HTMLInputElement>(null)
  const sessions = useStore((s) => s.sessions)
  const engines = useStore((s) => s.engines)

  useEffect(() => { setDraft(readDraft(draftId, props.initialText)); setPending([]); setSuggest(null) }, [draftId]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { writeDraft(draftId, draft) }, [draftId, draft])
  useEffect(() => {
    if (!props.inject) return
    const back = props.inject.text
    // Replace (a saved prompt): the words go, the files and chats placed in the text stay after the new words.
    const kept = (t: string) => Array.from(draftRefs(t), (r) => `[[${r}]]`).join(' ')
    setDraft((d) => ({
      ...d,
      text: props.inject?.replace ? [back, kept(d.text)].filter(Boolean).join(' ') : d.text.trim() ? `${back}\n\n${d.text}` : back,
    }))
    area.current?.focus()
  }, [props.inject?.n]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { if (!props.steering && delivery === 'steer') setDelivery('queue') }, [props.steering, delivery])
  useEffect(() => { if (props.autoFocus) area.current?.focus() }, [draftId, props.autoFocus])

  const placed = useMemo(() => draftRefs(draft.text), [draft.text])
  useEffect(() => { props.onWords?.(draftWords(draft.text)) }, [draft.text]) // eslint-disable-line react-hooks/exhaustive-deps
  const addFiles = (files: FileList | File[]) => {
    for (const file of Array.from(files)) {
      const key = crypto.randomUUID()
      if (isImage(file.name, file.type)) previews.set(key, URL.createObjectURL(file))
      setPending((p) => [...p, { key, name: file.name || 'file', size: file.size }])
      area.current?.insertRef('file', key)
      store.upload(file).then(
        (u) => {
          setPending((p) => p.filter((x) => x.key !== key))
          setDraft((d) => ({ ...d, uploads: [...d.uploads, { ...u, key }] }))
        },
        (e) => setPending((p) => p.map((x) => (x.key === key ? { ...x, error: (e as Error).message } : x))),
      )
    }
  }

  const matches = useMemo(() => {
    if (!suggest) return []
    if (suggest.kind === 'chat') {
      return sessions
        .filter((s) => s.id !== props.excludeChat && !placed.has(`chat:${s.id}`))
        .filter((s) => !suggest.query || s.title.toLowerCase().includes(suggest.query))
        .slice(0, 8)
        .map((s) => ({ key: s.id, session: s }))
    }
    return (props.commands ?? [])
      .filter((c) => c.name.toLowerCase().startsWith(suggest.query.slice(0)) || `/${c.name}`.toLowerCase().startsWith(suggest.query) || `$${c.name}`.toLowerCase().startsWith(suggest.query))
      .slice(0, 8)
      .map((c) => ({ key: c.name, command: c }))
  }, [suggest, sessions, props.commands, placed, props.excludeChat])

  const onText = (text: string) => {
    setDraft((d) => ({ ...d, text }))
    setSuggest(suggestAt(area.current?.before() ?? ''))
    setPick(0)
  }

  const choose = (i: number) => {
    const m: any = matches[i]
    if (!m || !suggest) return
    if (m.session) {
      const s: Session = m.session
      setDraft((d) => ({ ...d, chats: [...d.chats.filter((c) => c.id !== s.id), { id: s.id, title: s.title, engine: s.engine }] }))
      area.current?.insertRef('chat', s.id, suggest.typed)
    } else {
      const c: AgentCommand = m.command
      const prefix = c.name.startsWith('/') || c.name.startsWith('$') ? '' : suggest.lead === '$' ? '$' : '/'
      area.current?.insertText(`${prefix}${c.name} `, suggest.typed)
    }
    setSuggest(null)
    area.current?.focus()
  }

  const removeRef = (kind: 'file' | 'chat', key: string) => setDraft((d) => ({ ...d, text: d.text.split(`[[${kind}:${key}]]`).join('') }))
  const placedUploads = draft.uploads.filter((u) => placed.has(`file:${u.key}`))
  const placedPending = pending.filter((p) => placed.has(`file:${p.key}`))
  const hasDraft = !!draftWords(draft.text) || placedUploads.length > 0 || draft.chats.some((c) => placed.has(`chat:${c.id}`))
  const uploading = placedPending.some((p) => !p.error)
  const refused = placedPending.some((p) => p.error)
  const stop = busy && !hasDraft && !props.canSendEmpty && !!props.onStop
  const canSend = stop || ((hasDraft || props.canSendEmpty) && !uploading && !refused && !sending)

  const send = async () => {
    if (stop) return props.onStop?.()
    if (!canSend) return
    setSending(true)
    try {
      const out = outgoing(draft.text, draft.uploads, draft.chats)
      const ok = await props.onSend(out.text, out.uploads.map(({ key: _k, ...u }) => u), out.chats, busy ? delivery : null)
      if (ok !== false) {
        setDraft({ text: '', uploads: [], chats: [] })
        clearDraft(draftId)
      }
    } finally {
      setSending(false)
      area.current?.focus()
    }
  }

  const onKey = (e: React.KeyboardEvent<HTMLDivElement>) => {
    if (suggest && matches.length) {
      if (e.key === 'ArrowDown') { e.preventDefault(); setPick((p) => (p + 1) % matches.length); return }
      if (e.key === 'ArrowUp') { e.preventDefault(); setPick((p) => (p - 1 + matches.length) % matches.length); return }
      if (e.key === 'Tab' || (e.key === 'Enter' && !e.shiftKey)) { e.preventDefault(); choose(pick); return }
      if (e.key === 'Escape') { e.preventDefault(); setSuggest(null); return }
    }
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault()
      void send()
    }
  }

  const ring = props.context && props.context.size > 0 ? Math.min(1, props.context.used / props.context.size) : null

  return (
    <div
      className={`composer${dragging ? ' dragging' : ''}`}
      onDragOver={(e) => { if (e.dataTransfer.types.includes('Files')) { e.preventDefault(); setDragging(true) } }}
      onDragLeave={() => setDragging(false)}
      onDrop={(e) => { e.preventDefault(); setDragging(false); if (e.dataTransfer.files.length) addFiles(e.dataTransfer.files) }}
    >
      {props.head}
      {suggest && matches.length > 0 && (
        <div className="suggest" role="listbox">
          {matches.map((m: any, i) => (
            <button key={m.key} role="option" aria-selected={i === pick} className={i === pick ? 'on' : ''} onMouseDown={(e) => { e.preventDefault(); choose(i) }}>
              {m.session ? (
                <><CrewFace look={lookFor(m.session.engine, engines)} state="idle" size={18} animate={false} /><span className="ellipsis">{m.session.title}</span></>
              ) : (
                <><code>{m.command.name.startsWith('/') || m.command.name.startsWith('$') ? m.command.name : `/${m.command.name}`}</code><span className="muted ellipsis">{m.command.description}</span></>
              )}
            </button>
          ))}
        </div>
      )}
      <RefInput
        ref={area}
        value={draft.text}
        placeholder={props.placeholder}
        onChange={onText}
        onKeyDown={onKey}
        onCaret={(key) => { if (!key || ['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(key)) setSuggest(suggestAt(area.current?.before() ?? '')) }}
        onPasteFiles={addFiles}
        renderRef={(kind, key) => {
          const remove = () => removeRef(kind, key)
          if (kind === 'chat') {
            const c = draft.chats.find((x) => x.id === key)
            const s = sessions.find((x) => x.id === key)
            return <Chip className="chat-chip ref-chip" icon={<CrewFace look={lookFor(s?.engine ?? c?.engine, engines)} state="idle" size={16} animate={false} />}
              onRemove={remove}>{s?.title ?? c?.title ?? 'Chat'}</Chip>
          }
          const u = draft.uploads.find((x) => x.key === key)
          const p = pending.find((x) => x.key === key)
          const src = previews.get(key)
          if (src && (u || (p && !p.error))) {
            const pics = draft.uploads.filter((x) => placed.has(`file:${x.key}`) && previews.has(x.key)).map((x) => ({ src: previews.get(x.key)!, name: x.name }))
            return (
              <span className={`ref-pic${u ? '' : ' uploading'}`} title={u ? `${u.name} · ${bytes(u.size)}` : 'Uploading…'}>
                <img src={src} alt={u?.name ?? p?.name ?? ''} onClick={() => u && openLightbox(pics, Math.max(0, pics.findIndex((x) => x.src === src)))} />
                <IconButton size="xs" label="Remove" onClick={(e) => { e.stopPropagation(); remove() }}><X /></IconButton>
              </span>
            )
          }
          if (u) return <Chip className="ref-chip" title={u.name} icon={isImage(u.name, u.mime) ? <ImageIcon /> : <FileIcon />} meta={bytes(u.size)} onRemove={remove}>{u.name}</Chip>
          if (p) return <Chip className="ref-chip" title={p.error} tone={p.error ? 'failed' : 'busy'} icon={<FileIcon />} meta={p.error ? 'not uploaded' : 'uploading…'} onRemove={remove}>{p.name}</Chip>
          return <Chip className="ref-chip" tone="failed" icon={<FileIcon />} onRemove={remove}>File not here any more</Chip>
        }}
      />
      <div className="composer-row">
        <Popover open={addOpen} onClose={() => setAddOpen(false)} placement="up-start"
          trigger={<IconButton label="Add a photo or files" active={addOpen} className={addOpen ? 'turned' : ''} onClick={() => setAddOpen(!addOpen)}><Plus /></IconButton>}>
          <Menu>
            <MenuItem icon={<Camera />} onClick={() => { setAddOpen(false); setCamera(true) }}>Camera</MenuItem>
            <MenuItem icon={<Paperclip />} onClick={() => { setAddOpen(false); fileInput.current?.click() }}>Attach files</MenuItem>
          </Menu>
        </Popover>
        <input ref={fileInput} type="file" multiple hidden onChange={(e) => { if (e.target.files) addFiles(e.target.files); e.target.value = '' }} />
        {camera && <CameraDialog onClose={() => { setCamera(false); area.current?.focus() }} onPhoto={(file) => { setCamera(false); addFiles([file]); area.current?.focus() }} />}
        {props.left}
        {props.steps ? <span className="steps-pill"><span className="shimmer">{props.steps === 1 ? '1 step' : `${props.steps} steps`}</span></span> : null}
        <span className="grow" />
        {busy && (hasDraft || props.canSendEmpty) && (
          <Popover open={deliveryOpen} onClose={() => setDeliveryOpen(false)} placement="up-end"
            trigger={<Pill onClick={() => setDeliveryOpen(!deliveryOpen)}>{DELIVERY.find((d) => d.id === delivery)?.label} <CaretDown /></Pill>}>
            <Menu label="While the task is running" wide>
              {DELIVERY.filter((d) => d.id !== 'steer' || props.steering).map((d) => (
                <MenuItem key={d.id} checked={d.id === delivery} hint={d.hint} onClick={() => { setDelivery(d.id); setDeliveryOpen(false) }}>{d.label}</MenuItem>
              ))}
            </Menu>
          </Popover>
        )}
        {ring !== null && props.context && (
          <Popover
            placement="up-end"
            open={contextOpen}
            onClose={() => setContextOpen(false)}
            trigger={
              <button className="ring" title={`Context ${Math.round(ring * 100)}% used`} onClick={() => setContextOpen(!contextOpen)} aria-expanded={contextOpen}>
                <svg viewBox="0 0 36 36" width={26} height={26}>
                  <circle cx={18} cy={18} r={15} className="ring-track" />
                  <circle cx={18} cy={18} r={15} className={`ring-fill ${tone(ring)}`} strokeDasharray={`${ring * 94.2} 94.2`} />
                </svg>
                <span>{Math.round(ring * 100)}</span>
              </button>
            }
          >
            <ContextCard used={props.context.used} size={props.context.size} native={!!props.compactNative}
              onCompact={props.onCompact ? () => { setContextOpen(false); props.onCompact!() } : undefined} />
          </Popover>
        )}
        <button className={`send${canSend ? ' on' : ''}`} disabled={!canSend} onClick={() => void send()} title={stop ? 'Stop' : refused ? 'Remove the file that could not be uploaded' : uploading ? 'Waiting for the upload' : props.sendLabel ?? 'Send (Enter)'}>
          {stop ? <Stop weight="fill" /> : <ArrowUp weight="bold" />}
        </button>
      </div>
    </div>
  )
}

const tone = (f: number) => (f > 0.85 ? 'hot' : f > 0.6 ? 'warm' : '')

/** The context ring's card (the app's ContextCard): tokens used, left and the window, and Compact now. */
function ContextCard({ used, size, native, onCompact }: { used: number; size: number; native: boolean; onCompact?: () => void }) {
  const f = Math.min(1, Math.max(0, used / size))
  return (
    <PopCard label="Context" title="Context" aside={<b className={`tone ${tone(f)}`}>{Math.round(f * 100)}%</b>}>
      <div className="bar"><span className={tone(f)} style={{ width: `${f * 100}%` }} /></div>
      <div className="token-line"><span>Used</span><span className="mono">{used.toLocaleString()}</span></div>
      <div className="token-line"><span>Left</span><span className="mono">{Math.max(0, size - used).toLocaleString()}</span></div>
      <div className="token-line"><span>Window</span><span className="mono">{size.toLocaleString()}</span></div>
      {onCompact && (
        <>
          <Button full icon={<ArrowsInSimple />} onClick={onCompact}>Compact now</Button>
          <div className="small muted">{native ? "Runs the agent's /compact after this turn." : 'A fresh session takes over after this turn.'}</div>
        </>
      )}
    </PopCard>
  )
}

export type { EngineInfo }
