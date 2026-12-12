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

/** A draft's text without its refs (is there anything typed?). */
export const draftWords = (text: string) => text.replace(DRAFT, '').trim()

/**
 * The message to send from a draft: refs to the draft's files and chats become refs by position in the lists sent
 * with it, which hold only what the text places, in the order placed. Refs to anything not there are dropped.
 */
export function outgoing<U extends { key: string }>(text: string, uploads: U[], chats: ChatRef[]): { text: string; uploads: U[]; chats: ChatRef[] } {
  const sendUploads: U[] = []
  const sendChats: ChatRef[] = []
  const out = text.replace(DRAFT, (_all, kind: string, key: string) => {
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
  })
  return { text: out.trim(), uploads: sendUploads, chats: sendChats }
}
