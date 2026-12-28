/**
 * The numbers of the owner's margin notes, where a reply answers them as "[2]" or "[1, 3]" (the agent gets the notes
 * numbered like that). The app's data/NoteTags.kt has the same rules and test cases: change both.
 */
export interface NoteTag { start: number; end: number; notes: number[] }

/** Where [text] (never code or a link) names notes 1 to [count]. "list[1]" is not one, "[1][2]" is two. */
export function noteTags(text: string, count: number): NoteTag[] {
  if (!count || !text.includes('[')) return []
  const out: NoteTag[] = []
  for (const m of text.matchAll(/\[(\d{1,2}(?:\s*,\s*\d{1,2})*)\]/g)) {
    const start = m.index
    if (start > 0 && /[\p{L}\p{N}_)\]]/u.test(text[start - 1]) && out[out.length - 1]?.end !== start) continue
    const notes = m[1].split(',').map(Number)
    if (notes.every((n) => n >= 1 && n <= count)) out.push({ start, end: start + m[0].length, notes })
  }
  return out
}

/** Which message's notes a reply answers: the one before it. Two with notes that ran together: neither, since both have
 *  a number 1. */
export class NotedTurn<T> {
  now: T | undefined
  private over = true
  private unanswered = 0
  joined(message: T, notes: number) {
    if (this.over) this.now = undefined
    if (notes) { this.unanswered++; this.now = this.unanswered > 1 ? undefined : message }
    this.over = false
  }
  replied() { this.unanswered = 0 }
  ended() { this.over = true; this.unanswered = 0 }
}
