/** The words of a wait (server `waits.py`), the same as the app's Waits.kt. */
import type { Wait } from './models.ts'
import { capitalize, dayOf, dueText, isToday, shortTime } from './format.ts'

const when = (iso: string) => (isToday(iso) ? shortTime(iso) : `${dayOf(iso)} ${shortTime(iso)}`)

/** "Expected 20:15, in 45 min", "Since 18:21" when nobody knows how long it takes. */
export function waitTime(w: Wait, now = Date.now()): string {
  const due = w.expect_at ?? w.at
  if (w.status === 'failed' || !due) return `Since ${when(w.created_at)}`
  return `${w.expect_at ? 'Expected' : 'At'} ${when(due)}, ${dueText(due, now)}`
}

export const waitTitle = (w: Wait) => (w.own ? 'Something the agent watches itself' : capitalize(w.what))

/** What the owner has to know about it; null: nothing special. */
export const waitNote = (w: Wait): string | null =>
  w.waking ? 'Waking…'
    : w.status === 'failed' ? w.detail || 'It is over, but the agent stopped with an error when Krewd woke it. Wake it again once that is fixed.'
    : w.own ? 'Krewd cannot wake this chat: the wait is lost if Krewd restarts.' : null
