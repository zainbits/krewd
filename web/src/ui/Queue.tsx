/**
 * The owner's messages waiting for the running turn, inside the composer's glass (the app's QueueStrip), and the
 * header over a message being edited (EditHead). A click on a message opens it in the composer, in its place: Krewd
 * keeps it from the agent meanwhile (store.startEdit). Remove takes one back, with an Undo for a few seconds.
 */
import { useEffect, useRef, useState } from 'react'
import { ArrowsClockwise, Check, File as FileIcon, Globe, Hourglass, Image as ImageIcon, NotePencil, PencilSimple, X } from '@phosphor-icons/react'
import type { BrowserTabRef, ChatRef, FileRef } from '../lib/models'
import { plainRefs } from '../lib/refs'
import { store, type OutboxMsg } from '../lib/store'
import type { ChatItem, Note } from '../lib/timeline'
import { attachmentUrl } from './Composer'
import { Button, Chip, IconButton } from './kit'
import { isPicture } from '../lib/pictures'
import { useBlob } from './Pictures'

export type UserItem = Extract<ChatItem, { type: 'user' }>
/** A waiting message: the server's ([item]), or one still on its way there; [saving]: its edit is. */
export interface Waiting {
  key: string; text: string; files: { name: string; mime?: string | null; path?: string }[]; notes: number; chats: ChatRef[]
  item: UserItem | null; saving?: boolean; edited?: boolean
}

const UNDO_MS = 6000

/** A waiting message in one line: its text, or its first margin note when it has none. */
function queuedText(m: { text: string; attachments: { name: string }[]; chats: ChatRef[]; notes?: Note[]; tabs?: BrowserTabRef[] }): string {
  const first = m.notes?.[0]
  // Pictures show beside it, so their names stay out of the line.
  const files = m.attachments.map((f) => ({ name: isPicture(f) ? '' : f.name }))
  const tidy = (t: string) => plainRefs(t, files, m.chats).replace(/\s+/g, ' ').replace(/ ([,.!?;:])/g, '$1').trim()
  return tidy(m.text) || (first ? tidy(first.note ?? '') || first.quote : '') || m.attachments.map((f) => f.name).join(', ')
    || (m.tabs ?? []).map((t) => t.title || t.url).join(', ')
}

/** What waits, in the order it is sent: the server's messages, each with its edit while that is saved, then unsent ones. */
export function waitingRows(items: UserItem[], outbox: OutboxMsg[]): Waiting[] {
  const row = (m: UserItem | OutboxMsg, key: string, item: UserItem | null) => ({
    key, item, text: queuedText(m), notes: m.notes?.length ?? 0, chats: m.chats,
    files: m.attachments.map((f) => ({ name: f.name, mime: f.mime, path: 'path' in f ? (f as FileRef).path : f.id.startsWith('/') ? f.id : undefined })),
  })
  return [
    ...items.map((m) => {
      const edit = outbox.find((o) => o.edits === m.messageId && m.state === 'editing')
      return edit ? { ...row(edit, m.key, m), saving: true } : { ...row(m, m.key, m), edited: m.edited }
    }),
    ...outbox.filter((o) => !o.edits).map((o) => row(o, `local-${o.clientId}`, null)),
  ]
}

function Thumb({ path }: { path: string }) {
  const { url } = useBlob(attachmentUrl(path))
  return <span className="queue-thumb">{url && <img src={url} alt="" />}</span>
}

const count = (n: number, one: string) => `${n} ${one}${n === 1 ? '' : 's'}`

export function Queue({ chatId, rows, busy }: { chatId: string; rows: Waiting[]; busy: boolean }) {
  // Removed a moment ago: its place shows Undo until the time is up.
  const [removed, setRemoved] = useState<{ messageId: string; at: number } | null>(null)
  const timer = useRef<number | undefined>(undefined)
  useEffect(() => () => window.clearTimeout(timer.current), [])
  const opening = useRef(false)
  const open = async (m: Waiting) => {
    if (opening.current || !canEdit(m)) return
    opening.current = true
    try { await store.startEdit(chatId, m.item!) } finally { opening.current = false }
  }
  const remove = async (m: Waiting, at: number) => {
    const messageId = m.item!.messageId!
    if (!await store.withdraw(chatId, messageId)) return
    setRemoved({ messageId, at })
    window.clearTimeout(timer.current)
    timer.current = window.setTimeout(() => setRemoved(null), UNDO_MS)
  }
  const undo = async () => {
    if (removed && await store.restoreMessage(chatId, removed.messageId)) setRemoved(null)
  }
  if (!rows.length && !removed) return null
  const undoRow = removed && (
    <div key="removed" className="queue-item gone"><span className="grow">Message removed</span><Button variant="text" onClick={() => void undo()}>Undo</Button></div>
  )
  const list = rows.map((m, i) => {
    const pics = m.files.filter(isPicture)
    const shown = pics.find((f) => f.path)
    const others = m.files.length - pics.length
    const held = m.item?.state === 'editing' && !m.saving
    return (
      <div key={m.key} className="queue-item">
        <button className="queue-open" disabled={!canEdit(m)} onClick={() => void open(m)} title={canEdit(m) ? 'Edit' : undefined}>
          <span className="queue-num">{i + 1}</span>
          <span className="grow min0">
            <span className="two-lines">{m.text}</span>
            {(m.saving || held || m.edited || m.notes > 0 || m.files.length > 0 || m.chats.length > 0) && (
              <span className="queue-meta">
                {m.saving ? <b><ArrowsClockwise /> Saving…</b> : held ? <b><PencilSimple /> Held for you: open it to go on</b> : m.edited ? <b><Check weight="bold" /> Edited</b> : null}
                {m.notes > 0 && <span><NotePencil /> {count(m.notes, 'note')}</span>}
                {pics.length > 0 && <span><ImageIcon /> {count(pics.length, 'photo')}</span>}
                {others > 0 && <span><FileIcon /> {count(others, 'file')}</span>}
                {m.chats.length > 0 && <span>@ {count(m.chats.length, 'chat')}</span>}
              </span>
            )}
          </span>
          {shown && <Thumb path={shown.path!} />}
        </button>
        {canEdit(m) && <IconButton size="s" label="Remove" onClick={() => void remove(m, i)}><X /></IconButton>}
      </div>
    )
  })
  if (undoRow) list.splice(Math.min(removed!.at, list.length), 0, undoRow)
  return (
    <div className="queue">
      <div className="queue-head"><Hourglass /> {rows.length === 0 ? 'Nothing waits' : `${count(rows.length, 'message')} ${rows.length === 1 ? 'waits' : 'wait'} · ${rows.some((r) => r.item?.parked) ? 'sent when its card goes on' : busy ? 'sent when this turn ends' : 'sending'}`}</div>
      <div className="queue-list">{list}</div>
    </div>
  )
}

/** The server has it and it can be opened or removed (not while a steer or its own edit is on the way). */
export const canEdit = (m: Waiting) => !!m.item?.messageId && !m.saving && (m.item.state === 'queued' || m.item.state === 'editing')

/** Over the composer while it edits a waiting message: which one, and Cancel. The agent's turn may end meanwhile ([passed]). */
export function EditHead({ chatId, place, of, passed, busy, tabs, onCancel }: {
  chatId: string; place: number; of: number; passed: boolean; busy: boolean; tabs: BrowserTabRef[]; onCancel: () => void
}) {
  return (
    <>
      <div className="edit-head">
        <PencilSimple weight="bold" />
        <span className="grow min0 col">
          <b>{passed ? 'Held for you' : of > 1 && place > 0 ? `Editing message ${place} of ${of}` : 'Editing the waiting message'}</b>
          <span className="small muted">{passed ? (busy ? 'The others went ahead' : 'The agent finished its turn') : 'Your unsent text is kept'}</span>
        </span>
        <Button variant="text" onClick={onCancel}>{passed ? 'Send as it was' : 'Cancel'}</Button>
      </div>
      {tabs.length > 0 && (
        <div className="edit-tabs">{tabs.map((t) => <Chip key={t.id} icon={<Globe />} title={t.url} onRemove={() => store.removeEditTab(chatId, t.id)}>{t.title || t.url || 'Browser tab'}</Chip>)}</div>
      )}
    </>
  )
}
