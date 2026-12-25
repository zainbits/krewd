/**
 * An on-screen keyboard has no useful key events: it changes a text box. This turns each change of a hidden box into
 * what was typed: how many characters went from the end, and what came after them (autocorrect replaces a word this way).
 */
export function typed(was: string, now: string): { removed: number; added: string } {
  const a = Array.from(was)
  const b = Array.from(now)
  let same = 0
  while (same < a.length && same < b.length && a[same] === b[same]) same++
  return { removed: a.length - same, added: b.slice(same).join('') }
}
