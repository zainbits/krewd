/**
 * Unsent text with its files and chats, per draft in this browser (localStorage): a chat's id, the new-task sheet's
 * keys, or a queued message being edited (store.ts, editKey).
 */
import type { ChatRef } from './models'
import type { Upload } from './store'
import { draftRefs } from './refs'

/** An upload in a draft: [key] is its place in the text (`[[file:KEY]]`), given when it is picked. */
export type DraftUpload = Upload & { key: string }
export interface Draft { text: string; uploads: DraftUpload[]; chats: ChatRef[] }
const draftKey = (k: string) => `krewd.draft.${k}`

export function readDraft(k: string, initial = '', notes: string[] = []): Draft {
  try {
    const d = JSON.parse(localStorage.getItem(draftKey(k)) ?? 'null')
    if (d && typeof d.text === 'string') {
      // A draft from before refs sat in the text: its files and chats go at its end.
      let text: string = d.text
      const uploads: DraftUpload[] = (d.uploads ?? []).map((u: DraftUpload) => ({ ...u, key: u.key ?? u.id }))
      const chats: ChatRef[] = d.chats ?? []
      const placed = draftRefs([text, ...notes].join('\n'))
      const missing = [...uploads.filter((u) => !placed.has(`file:${u.key}`)).map((u) => `[[file:${u.key}]]`),
        ...chats.filter((c) => !placed.has(`chat:${c.id}`)).map((c) => `[[chat:${c.id}]]`)]
      if (missing.length) text = `${text}${text && !text.endsWith(' ') ? ' ' : ''}${missing.join(' ')} `
      return { text, uploads, chats }
    }
  } catch { /* none */ }
  return { text: initial, uploads: [], chats: [] }
}
/** Only what the texts still place is kept, or what was taken out would come back with the next reload. */
export function writeDraft(k: string, d: Draft, notes: string[]) {
  const placed = draftRefs([d.text, ...notes].join('\n'))
  const uploads = d.uploads.filter((u) => placed.has(`file:${u.key}`))
  const chats = d.chats.filter((c) => placed.has(`chat:${c.id}`))
  if (!d.text && !uploads.length && !chats.length) localStorage.removeItem(draftKey(k))
  else saveDraft(k, { text: d.text, uploads, chats })
}
export const saveDraft = (k: string, d: Draft) => localStorage.setItem(draftKey(k), JSON.stringify(d))
export const clearDraft = (k: string) => localStorage.removeItem(draftKey(k))
/** Whether an unsent text in this browser (a draft, or a margin note) places this file. */
export function placesFile(key: string): boolean {
  const ref = `[[file:${key}]]`
  return Object.keys(localStorage).some((k) => (k.startsWith(draftKey('')) || k === 'krewd.notes') && !!localStorage.getItem(k)?.includes(ref))
}
