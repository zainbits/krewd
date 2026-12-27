/**
 * Writing to an agent (the app's Composer): the text on top, controls under it. Unsent text, attached files and
 * chats are kept in this browser per chat (localStorage), so leaving the chat or reloading loses nothing. Files upload
 * as soon as they are picked, dropped, pasted or taken with the camera (the + menu). Chats (@) and files sit in the
 * text where they were added, as chips and pictures (RefInput), and the agent reads them in that spot (lib/refs).
 * Enter sends, Shift+Enter is a new line (on a phone's keyboard Enter is a new line and the button sends); / suggests the agent's own commands. While a turn runs, a message steers
 * into it, waits for it, or interrupts it.
 *
 * A file goes where the caret is, or last was: the composer's text, or a margin note's field in its [head]
 * (ComposerFiles gives those fields the same files). All of a message's files are kept with the draft here; the texts
 * say where each one is.
 *
 * With [edit] it edits a queued message instead: the same box over the edit's own draft, with Save in place of Send.
 *
 * It grows upwards with its text, 7 lines in a chat, and then only the text scrolls; from 4 lines on it has a header to
 * make it as high as the chat or fold it into one bar ([size], MessageBox.tsx). As a [sheet] (a new task) it grows as far
 * as there is room, and the text sits on a card of its own.
 */
import { createContext, useEffect, useImperativeHandle, useLayoutEffect, useMemo, useRef, useState, type ReactNode, type Ref } from 'react'
import { ArrowUp, Check, Paperclip, Stop, File as FileIcon, CaretDown, Image as ImageIcon, Plus, Camera, X } from '@phosphor-icons/react'
import type { AgentCommand, ChatRef, Session } from '../lib/models'
import { prunePictures, readPicture, savePicture } from '../lib/cache'
import { clearDraft, placesFile, readDraft, writeDraft, type Draft } from '../lib/draft'
import { store, useStore, type Upload } from '../lib/store'
import { isTouch } from '../lib/device'
import { ENTER } from '../lib/shortcuts'
import { bytes } from '../lib/format'
import { CrewFace, lookFor } from './CrewFace'
import { Chip, IconButton, Menu, MenuItem, Pill, Popover, cx } from './kit'
import { CameraDialog } from './Camera'
import { openLightbox } from './Lightbox'
import { BoxHeader, HEADER_LINES, MiniBar, type BoxSize } from './MessageBox'
import { RefInput, type RefInputHandle } from './RefInput'
import { draftRefs, draftWords, outgoing } from '../lib/refs'

interface Pending { key: string; name: string; size: number; error?: string }

const isImage = (name: string, mime?: string | null) => !!mime?.startsWith('image/') || /\.(png|jpe?g|gif|webp|avif|bmp)$/i.test(name)
/** Pictures by their key in the draft, shown in the text until sent. A copy in this browser (lib/cache) brings them back after a reload. */
const previews = new Map<string, string>()
const fetching = new Set<string>()
let tidying: ReturnType<typeof setTimeout> | undefined
/** Drops the copies of pictures sent or taken out, once the drafts have settled (switching chats rewrites them). */
const tidyPictures = () => { clearTimeout(tidying); tidying = setTimeout(() => void prunePictures(placesFile), 2000) }
/** Where a sent file's bytes are, by its path on Krewd's machine. */
export const attachmentUrl = (path: string) => `/api/attachments/${encodeURIComponent(path.split('/').pop() ?? path)}`
/** What a message says, to tell whether an edit changed it. */
export const draftSignature = (out: { text: string; notes: string[]; uploads: { id: string }[]; chats: ChatRef[] }) =>
  JSON.stringify([out.text, out.notes, out.uploads.map((u) => u.id), out.chats.map((c) => c.id)])
/** What the composer gives the margin notes' fields inside it (Notes.tsx), so they hold files like its own text. */
export interface ComposerFilesHandle {
  renderRef: (kind: 'file' | 'chat', key: string, remove: () => void) => ReactNode
  /** Uploads [files] and puts them into [box] at its caret. */
  addFiles: (files: FileList | File[], box: RefInputHandle | null) => void
  /** The caret is in this field now; [box] finds it again when a file is added (null: it is gone). */
  focused: (box: () => RefInputHandle | null) => void
  focusText: () => void
}
export const ComposerFiles = createContext<ComposerFilesHandle | null>(null)

const NO_NOTES: string[] = []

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

/** What the screen round a message box needs from it. */
export interface ComposerHandle { focus: () => void }

export function Composer(props: {
  handle?: Ref<ComposerHandle>
  draftId: string
  /** The text when nothing is saved for this draft yet (a proposal's message). */
  initialText?: string
  placeholder: string
  autoFocus?: boolean
  busy?: boolean
  steering?: boolean
  commands?: AgentCommand[]
  /** The agent pill, in the row of buttons (none while a queued message is edited). */
  pill?: ReactNode
  /** In a chat: how much room the box takes, and [title] for its header. [linked]: in the header at full height. */
  size?: BoxSize
  onSize?: (size: BoxSize) => void
  /** Out of the minimised bar, back to the size it had. */
  onReopen?: () => void
  title?: string
  linked?: ReactNode
  /** What waits besides the text, for the minimised bar: "2 notes". */
  extras?: string[]
  /** A new task's box: its text on a card, [below] between it and the buttons, [lead] in place of the + (a proposal takes no files). */
  sheet?: boolean
  below?: ReactNode
  lead?: ReactNode
  /** In place of Send: more than one way to send (a new card's Assign and Backlog; a card's changes now or when free).
   *  A click tells [onSend] its id as the delivery; Enter is the main one. */
  choices?: { id: string; label: string; main?: boolean; hint?: string }[]
  /** Said over the row once there is something to send (why there are [choices]); without it they always show. */
  choiceNote?: string
  /** No @ suggestions: a card's idea takes files only. */
  noChats?: boolean
  /** Right before Send. */
  aside?: ReactNode
  /** The caret went into one of its texts. */
  onWriting?: () => void
  /** Shown inside the composer's glass above the text (the chat's waiting messages): one surface, no seam. */
  head?: ReactNode
  sendLabel?: string
  canSendEmpty?: boolean
  /** The margin notes' texts, which may place files too; sent back to [onSend] with their refs by position. */
  notes?: string[]
  onSend: (text: string, uploads: Upload[], chats: ChatRef[], delivery: string | null, notes: string[]) => boolean | void | Promise<boolean | void>
  onStop?: () => void
  excludeChat?: string
  /** Text put back into the composer (a queued message taken back to edit), each time [n] changes. */
  inject?: { text: string; n: number; replace?: boolean } | null
  /** Editing a queued message: what it was ([draftSignature]), so Save needs a change; [changed]: something outside
   *  this draft did (a note or tab taken out). [passed]: its turn has gone, so it is sent instead. Esc cancels. */
  edit?: { was: string; changed: boolean; passed: boolean; onCancel: (changed: boolean) => void }
  /** Arrow up in an empty box: the last waiting message opens for editing. */
  onEditLast?: () => void
  /** The draft's words (without its files and chats), each time they change: a saved prompt's Save offers them. */
  onWords?: (words: string) => void
}) {
  const { draftId, busy, notes = NO_NOTES, size = 'auto' } = props
  const [draft, setDraft] = useState<Draft>(() => readDraft(draftId, props.initialText, notes))
  const [pending, setPending] = useState<Pending[]>([])
  const [delivery, setDelivery] = useState<string>(props.steering ? 'steer' : 'queue')
  const [deliveryOpen, setDeliveryOpen] = useState(false)
  const [addOpen, setAddOpen] = useState(false)
  const [camera, setCamera] = useState(false)
  const [suggest, setSuggest] = useState<Suggest | null>(null)
  const [pick, setPick] = useState(0)
  const [sending, setSending] = useState(false)
  const [dragging, setDragging] = useState(false)
  const area = useRef<RefInputHandle>(null)
  /** The field the caret is or last was in: a note's, else (null, or that note is gone) the composer's text. */
  const field = useRef<(() => RefInputHandle | null) | null>(null)
  const caretBox = () => field.current?.() ?? area.current
  const [lines, setLines] = useState(1)
  const fileInput = useRef<HTMLInputElement>(null)
  const photoInput = useRef<HTMLInputElement>(null)
  const sessions = useStore((s) => s.sessions)
  const engines = useStore((s) => s.engines)

  useEffect(() => { setDraft(readDraft(draftId, props.initialText, notes)); setPending([]); setSuggest(null); field.current = null }, [draftId]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { writeDraft(draftId, draft, notes) }, [draftId, draft, notes])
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

  useImperativeHandle(props.handle, () => ({ focus: () => area.current?.focus() }))
  // Another size: the caret stays in sight, and a box opened again goes on where it was.
  const sizeBefore = useRef(size)
  useLayoutEffect(() => {
    if (sizeBefore.current === size) return
    if (sizeBefore.current === 'mini') area.current?.focus()
    sizeBefore.current = size
    area.current?.reveal()
  }, [size])

  // Pictures not in this page yet, got once each for their places in the text: a queued message's own from the server,
  // unsent ones (after a reload) from this browser's copy.
  const [, drawn] = useState(0)
  useEffect(() => {
    for (const u of draft.uploads) {
      if (!isImage(u.name, u.mime) || previews.has(u.key) || fetching.has(u.key)) continue
      fetching.add(u.key)
      const got = u.id.startsWith('/') ? store.blobUrl(attachmentUrl(u.id)) : readPicture(u.key).then((b) => b && URL.createObjectURL(b))
      got.then((url) => { if (url) { previews.set(u.key, url); drawn((n) => n + 1) } }, () => { /* it stays a chip */ })
        .finally(() => fetching.delete(u.key))
    }
  }, [draft.uploads])
  useEffect(tidyPictures, [draftId])

  const placed = useMemo(() => draftRefs(draft.text), [draft.text])
  const placedAny = useMemo(() => draftRefs([draft.text, ...notes].join('\n')), [draft.text, notes])
  useEffect(() => { props.onWords?.(draftWords(draft.text)) }, [draft.text]) // eslint-disable-line react-hooks/exhaustive-deps
  const addFiles = (files: FileList | File[], box = caretBox()) => {
    for (const file of Array.from(files)) {
      const key = crypto.randomUUID()
      if (isImage(file.name, file.type)) {
        previews.set(key, URL.createObjectURL(file))
        void savePicture(key, file)
      }
      setPending((p) => [...p, { key, name: file.name || 'file', size: file.size }])
      box?.insertRef('file', key)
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
        .filter((s) => !s.manager && s.id !== props.excludeChat && !placed.has(`chat:${s.id}`))
        .filter((s) => !suggest.query || s.title.toLowerCase().includes(suggest.query))
        .slice(0, 8)
        .map((s) => ({ key: s.id, session: s }))
    }
    return (props.commands ?? [])
      .filter((c) => c.name.toLowerCase().startsWith(suggest.query.slice(0)) || `/${c.name}`.toLowerCase().startsWith(suggest.query) || `$${c.name}`.toLowerCase().startsWith(suggest.query))
      .slice(0, 8)
      .map((c) => ({ key: c.name, command: c }))
  }, [suggest, sessions, props.commands, placed, props.excludeChat])

  const suggestHere = () => { const s = suggestAt(area.current?.before() ?? ''); return s?.kind === 'chat' && props.noChats ? null : s }
  const onText = (text: string) => {
    setDraft((d) => ({ ...d, text }))
    setSuggest(suggestHere())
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
  const placedUploads = draft.uploads.filter((u) => placedAny.has(`file:${u.key}`))
  const placedPending = pending.filter((p) => placedAny.has(`file:${p.key}`))
  const hasDraft = !!draftWords(draft.text) || placedUploads.length > 0 || draft.chats.some((c) => placed.has(`chat:${c.id}`))
  const uploading = placedPending.some((p) => !p.error)
  const refused = placedPending.some((p) => p.error)
  // Nothing written any more: an ordinary box again.
  useEffect(() => { if (!hasDraft && size !== 'auto') props.onSize?.('auto') }, [hasDraft]) // eslint-disable-line react-hooks/exhaustive-deps
  const edit = props.edit
  const changed = !edit || edit.changed || draftSignature(outgoing(draft.text, draft.uploads, draft.chats, notes)) !== edit.was
  const stop = busy && !hasDraft && !props.canSendEmpty && !!props.onStop
  const canSend = stop || ((hasDraft || props.canSendEmpty) && !uploading && !refused && !sending && (changed || !!edit?.passed))

  const choices = props.choices && (hasDraft || props.canSendEmpty || !props.choiceNote) ? props.choices : null
  const send = async (choice = choices?.find((c) => c.main)?.id) => {
    // On a phone the keyboard stays open only if it was.
    const typing = !isTouch() || !!(document.activeElement as HTMLElement | null)?.isContentEditable
    if (stop) return props.onStop?.()
    if (!canSend) return
    setSending(true)
    try {
      const out = outgoing(draft.text, draft.uploads, draft.chats, notes)
      const ok = await props.onSend(out.text, out.uploads.map(({ key: _k, ...u }) => u), out.chats, choice ?? (busy ? delivery : null), out.notes)
      if (ok !== false) {
        setDraft({ text: '', uploads: [], chats: [] })
        clearDraft(draftId)
        field.current = null
        tidyPictures()
      }
    } finally {
      setSending(false)
      if (typing) area.current?.focus()
    }
  }

  const onKey = (e: React.KeyboardEvent<HTMLDivElement>) => {
    if (suggest && matches.length) {
      if (e.key === 'ArrowDown') { e.preventDefault(); setPick((p) => (p + 1) % matches.length); return }
      if (e.key === 'ArrowUp') { e.preventDefault(); setPick((p) => (p - 1 + matches.length) % matches.length); return }
      if (e.key === 'Tab' || (e.key === 'Enter' && !e.shiftKey)) { e.preventDefault(); choose(pick); return }
      if (e.key === 'Escape') { e.preventDefault(); setSuggest(null); return }
    }
    if (e.key === 'Escape' && size === 'full') { e.preventDefault(); e.stopPropagation(); props.onSize?.('auto'); return }
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing && !isTouch()) {
      e.preventDefault()
      void send()
    }
    if (e.key === 'ArrowUp' && props.onEditLast && !draft.text && !e.nativeEvent.isComposing) {
      e.preventDefault()
      props.onEditLast()
    }
  }

  const renderRef: ComposerFilesHandle['renderRef'] = (kind, key, remove) => {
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
      const pics = placedUploads.filter((x) => previews.has(x.key)).map((x) => ({ src: previews.get(x.key)!, name: x.name }))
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
  }
  const forNotes: ComposerFilesHandle = {
    renderRef, addFiles, focused: (box) => { field.current = box }, focusText: () => area.current?.focus(),
  }

  const full = size === 'full'
  const header = !!props.onSize && size !== 'mini' && (full || lines >= HEADER_LINES)
  const files = placedUploads.length + placedPending.length
  return (
    <div
      className={cx('composer', dragging && 'dragging', edit && 'editing', props.sheet && 'sheet', header && 'grown', size)}
      // Its buttons and menus leave the caret (and a phone's keyboard) where it is.
      onMouseDown={(e) => { if (!(e.target as Element).closest('input, textarea, select, [contenteditable]')) e.preventDefault() }}
      onFocus={(e) => { if ((e.target as HTMLElement).isContentEditable) props.onWriting?.() }}
      onKeyDown={edit && ((e) => {
        if (e.key === 'Escape' && !e.defaultPrevented && (e.target as HTMLElement).isContentEditable) { e.stopPropagation(); edit.onCancel(changed) }
      })}
      onDragOver={(e) => { if (e.dataTransfer.types.includes('Files')) { e.preventDefault(); setDragging(true) } }}
      onDragLeave={() => setDragging(false)}
      onDrop={(e) => {
        setDragging(false)
        if (e.defaultPrevented) return // dropped on a text box, which took the files
        e.preventDefault()
        if (e.dataTransfer.files.length) addFiles(e.dataTransfer.files)
      }}
    >
      {size === 'mini' && <MiniBar words={draftWords(draft.text)} extras={[...(props.extras ?? []), ...(files ? [files === 1 ? '1 file' : `${files} files`] : [])]} onOpen={() => props.onReopen?.()} />}
      {header && <BoxHeader title={props.title ?? ''} full={full} extra={full && props.linked} onSize={(to) => props.onSize!(to)} />}
      {/* At full height only the message itself counts; the head stays with a queued message being edited. */}
      <div className="composer-head" hidden={full && !edit}><ComposerFiles.Provider value={forNotes}>{props.head}</ComposerFiles.Provider></div>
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
        onCaret={(key) => { if (!key || ['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(key)) setSuggest(suggestHere()) }}
        onFocus={() => { field.current = null }}
        onFiles={(files) => addFiles(files, area.current)}
        renderRef={(kind, key) => renderRef(kind, key, () => removeRef(kind, key))}
        onLines={setLines}
      />
      {props.below}
      {choices && props.choiceNote && <p className="choice-note small muted">{props.choiceNote}</p>}
      <div className="composer-row">
        {props.lead ?? <Popover open={addOpen} onClose={() => setAddOpen(false)} placement="up-start"
          trigger={<IconButton label="Add a photo or files" active={addOpen} className={addOpen ? 'turned' : ''} onClick={() => setAddOpen(!addOpen)}><Plus /></IconButton>}>
          <Menu>
            <MenuItem icon={<Camera />} onClick={() => { setAddOpen(false); if (isTouch()) photoInput.current?.click(); else setCamera(true) }}>Camera</MenuItem>
            <MenuItem icon={<Paperclip />} onClick={() => { setAddOpen(false); fileInput.current?.click() }}>Attach files</MenuItem>
          </Menu>
        </Popover>}
        <input ref={fileInput} type="file" multiple hidden onChange={(e) => { if (e.target.files) addFiles(e.target.files); e.target.value = '' }} />
        {/* A phone's own camera app takes the photo. */}
        <input ref={photoInput} type="file" accept="image/*" capture="environment" hidden onChange={(e) => { if (e.target.files) addFiles(e.target.files); e.target.value = '' }} />
        {camera && <CameraDialog onClose={() => { setCamera(false); caretBox()?.focus() }} onPhoto={(file) => { setCamera(false); addFiles([file]) }} />}
        {props.pill}
        {!props.pill && <span className="grow" />}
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
        {edit && !edit.passed && !isTouch() && <span className="keys small muted nowrap"><kbd>Esc</kbd> cancel · <kbd>{ENTER}</kbd> save</span>}
        {props.aside}
        {choices ? choices.map((c) => (
          <button key={c.id} className={cx('send wide choice', c.main && canSend && 'on')} disabled={!canSend} onMouseDown={(e) => e.preventDefault()} onClick={() => void send(c.id)} title={uploading ? 'Waiting for the upload' : c.hint}>{c.label}</button>
        )) : edit ? (
          <button className={`send wide${canSend ? ' on' : ''}`} disabled={!canSend} onMouseDown={(e) => e.preventDefault()} onClick={() => void send()}
            title={refused ? 'Remove the file that could not be uploaded' : uploading ? 'Waiting for the upload' : !changed && !edit.passed ? 'Nothing changed yet' : undefined}>
            {edit.passed ? <><ArrowUp weight="bold" /> Send</> : <><Check weight="bold" /> Save</>}
          </button>
        ) : <button className={`send${canSend ? ' on' : ''}`} disabled={!canSend} onMouseDown={(e) => e.preventDefault()} onClick={() => void send()} title={stop ? 'Stop' : refused ? 'Remove the file that could not be uploaded' : uploading ? 'Waiting for the upload' : props.sendLabel ?? 'Send (Enter)'}>
          {stop ? <Stop weight="fill" /> : <ArrowUp weight="bold" />}
        </button>}
      </div>
    </div>
  )
}
