/** Home's search (the app's HomeSearch.kt): every typed word is in the chat's title or its latest message. */
import type { Session } from './models'
import { plainPreview } from './format.ts'

/** The chats that match, those with every word in the title first, each part newest first. */
export function findChats(typed: string, chats: Session[]): Session[] {
  const words = typed.toLowerCase().split(/\s+/).filter(Boolean)
  const has = (text: string) => { const t = text.toLowerCase(); return (w: string) => t.includes(w) }
  const newest = chats.filter((s) => !s.manager).sort((a, b) => Date.parse(b.updated_at) - Date.parse(a.updated_at))
  const byTitle = newest.filter((s) => words.every(has(s.title)))
  const titled = new Set(byTitle)
  // The preview as the row shows it, so a link's hidden address does not match.
  return [...byTitle, ...newest.filter((s) => !titled.has(s) && words.every(has(`${s.title} ${plainPreview(s.last_text ?? '')}`)))]
}
