/**
 * What stands under each message (ui/MessageFoot.tsx): when it was sent, in the words people use, and what its copy
 * button copies. The app's data/MessageFoot.kt has the same rules and test cases: change both.
 */
import type { Note } from './timeline.ts'
import type { ChatRef } from './models'
import { plainRefs } from './refs.ts'

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']

/** "just now", "14:32", "Yesterday 09:10", "24 Dec, 18:05", "24 Dec 2025, 18:05"; "" when the time is not known. */
export function messageTime(iso?: string | null, now = new Date()): string {
  const at = new Date(iso ?? '')
  if (Number.isNaN(at.getTime())) return ''
  // Also a little ahead of this device's clock: the time is the server's.
  if (Math.abs(now.getTime() - at.getTime()) < 60_000) return 'just now'
  const time = `${String(at.getHours()).padStart(2, '0')}:${String(at.getMinutes()).padStart(2, '0')}`
  if (at.toDateString() === now.toDateString()) return time
  const yesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1)
  if (at.toDateString() === yesterday.toDateString()) return `Yesterday ${time}`
  return `${at.getDate()} ${MONTHS[at.getMonth()]}${at.getFullYear() === now.getFullYear() ? '' : ` ${at.getFullYear()}`}, ${time}`
}

/** A sent message as text: its margin notes first (the quoted words, then the note), then what was typed, with names
 *  in place of the files and chats in it. "" when it holds only files. */
export function sentText(m: { text: string; notes: Note[]; attachments: { name: string }[]; chats: ChatRef[] }): string {
  const plain = (t: string) => plainRefs(t, m.attachments, m.chats).trim()
  const notes = m.notes.map((n) => [...n.quote.trim().split('\n').map((l) => `> ${l}`), plain(n.note ?? '')].filter(Boolean).join('\n'))
  return [...notes, plain(m.text)].filter(Boolean).join('\n\n')
}
