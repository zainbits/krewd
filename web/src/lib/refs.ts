/**
 * Files and chats placed inside a message's text (server `refs.py`). A sent message's text holds `[[file:N]]` and
 * `[[chat:N]]`: the N-th (from 0) of its own attachments or chats, shown in the line where the owner put them. A
 * draft holds `[[file:KEY]]` (the upload's key in the draft) and `[[chat:ID]]` until it is sent ([outgoing]).
 */
import type { ChatRef } from './models'

export type Seg = { text: string } | { kind: 'file' | 'chat'; n: number }

const SENT = /\[\[(file|chat):(\d{1,3})\]\]/g
const DRAFT = /\[\[(file|chat):([0-9A-Za-z-]{6,})\]\]/g

/** A sent message's text in parts: plain text and refs, in order. */
export function segments(text: string): Seg[] {
  const out: Seg[] = []
  let at = 0
  for (const m of text.matchAll(SENT)) {
    if (m.index! > at) out.push({ text: text.slice(at, m.index) })
    out.push({ kind: m[1] as 'file' | 'chat', n: Number(m[2]) })
    at = m.index! + m[0].length
  }
  if (at < text.length) out.push({ text: text.slice(at) })
  return out
}

export const hasRefs = (text: string) => new RegExp(SENT.source).test(text)

/** A sent message's text with names in place of its refs (a one-line preview, text taken back to edit). */
export function plainRefs(text: string, files: { name: string }[], chats: ChatRef[]): string {
  return text.replace(SENT, (all, kind: string, n: string) => {
    const item = kind === 'file' ? files[Number(n)] : chats[Number(n)]
    return item ? (kind === 'file' ? (item as { name: string }).name : (item as ChatRef).title ?? 'chat') : all
  })
}

/** The refs a draft's text places, as `file:KEY` / `chat:ID`. */
export function draftRefs(text: string): Set<string> {
  return new Set(Array.from(text.matchAll(DRAFT), (m) => `${m[1]}:${m[2]}`))
}

export const draftParts = (text: string) => text.split(/(\[\[(?:file|chat):[0-9A-Za-z-]{6,}\]\])/g)
export const draftRef = (part: string): { kind: 'file' | 'chat'; key: string } | null => {
  const m = new RegExp(`^${DRAFT.source}$`).exec(part)
  return m ? { kind: m[1] as 'file' | 'chat', key: m[2] } : null
}

/**
 * The other way round: a sent message as a draft, to edit it. Each file gets a key ([keyOf]); files and chats the
 * texts do not place go at the end of the text, as the composer does with a draft's.
 */
export function incoming<F>(text: string, files: F[], chats: ChatRef[], notes: string[], keyOf: (file: F, i: number) => string):
  { text: string; notes: string[]; keys: string[] } {
  const keys = files.map(keyOf)
  const placed = new Set<string>()
  const swap = (t: string) => t.replace(SENT, (_all, kind: string, n: string) => {
    const key = kind === 'file' ? keys[Number(n)] : chats[Number(n)]?.id
    if (key === undefined) return ''
    placed.add(`${kind}:${key}`)
    return `[[${kind}:${key}]]`
  })
  const outNotes = notes.map(swap)
  const own = swap(text)
  const missing = [...keys.map((k) => `file:${k}`), ...chats.map((c) => `chat:${c.id}`)].filter((r) => !placed.has(r)).map((r) => `[[${r}]]`)
  return { text: missing.length ? `${own}${own && !/\s$/.test(own) ? ' ' : ''}${missing.join(' ')} ` : own, notes: outNotes, keys }
}

/** A draft's text without its refs (is there anything typed?). */
export const draftWords = (text: string) => text.replace(DRAFT, '').trim()

/**
 * The message to send from a draft: refs to the draft's files and chats become refs by position in the lists sent
 * with it, which hold only what the text and the margin [notes]' texts place, in the order placed. Refs to anything
 * not there are dropped.
 */
export function outgoing<U extends { key: string }>(text: string, uploads: U[], chats: ChatRef[], notes: string[] = []):
  { text: string; notes: string[]; uploads: U[]; chats: ChatRef[] } {
  const sendUploads: U[] = []
  const sendChats: ChatRef[] = []
  const swap = (t: string) => t.replace(DRAFT, (_all, kind: string, key: string) => {
    if (kind === 'file') {
      const u = uploads.find((x) => x.key === key)
      if (!u) return ''
      let i = sendUploads.indexOf(u)
      if (i < 0) i = sendUploads.push(u) - 1
      return `[[file:${i}]]`
    }
    const c = chats.find((x) => x.id === key)
    if (!c) return ''
    let i = sendChats.indexOf(c)
    if (i < 0) i = sendChats.push(c) - 1
    return `[[chat:${i}]]`
  }).trim()
  return { text: swap(text), notes: notes.map(swap), uploads: sendUploads, chats: sendChats }
}
