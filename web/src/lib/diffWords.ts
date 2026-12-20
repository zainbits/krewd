/**
 * The changed words of a change (the app's DiffModel.kt wordMarks): where a run of removed lines is followed by as
 * many added lines, each pair is compared word by word and what only one of the two has is marked.
 */
import type { ThemedToken } from 'shiki/core'
import type { DiffRow } from './diff'


/** At most this many removed lines are paired with the added lines after them. */
const MAX_PAIRED_LINES = 40
/** Table cells the word comparison may fill for one change (a pair of 40-word lines takes 1,600). */
const MAX_WORD_CELLS = 600_000

const wordChar = (c: string) => /[\p{L}\p{N}_]/u.test(c)

/** A line split into words, runs of spaces, and single other characters: their start offsets, then the end. */
function words(text: string): number[] {
  const out: number[] = []
  let i = 0
  while (i < text.length) {
    out.push(i)
    const c = text[i]
    if (wordChar(c)) while (i < text.length && wordChar(text[i])) i++
    else if (c === ' ' || c === '\t') while (i < text.length && (text[i] === ' ' || text[i] === '\t')) i++
    else i++
  }
  out.push(text.length)
  return out
}

/** Adds [from, to) to the spans, joined to the last one when it continues it. */
function span(marks: [number, number][], from: number, to: number) {
  const last = marks[marks.length - 1]
  if (last && last[1] === from) last[1] = to
  else marks.push([from, to])
}

const inked = (t: string) => t.replace(/[ \t]/g, '').length

/**
 * Compares a removed line with the added line that replaced it, word by word (longest common subsequence of
 * words, spaces and signs), and marks what only one of them has. Lines with little in common were rewritten, not
 * edited, and get no marks.
 */
function markPair(del: DiffRow, add: DiffRow, budget: { cells: number }) {
  const a = del.text, b = add.text
  if (!a || !b) return
  const wa = words(a), wb = words(b)
  const n = wa.length - 1, m = wb.length - 1
  if (n * m > budget.cells) return
  budget.cells -= n * m
  const sa = Array.from({ length: n }, (_, k) => a.slice(wa[k], wa[k + 1]))
  const sb = Array.from({ length: m }, (_, k) => b.slice(wb[k], wb[k + 1]))
  const width = m + 1
  const lcs = new Int32Array((n + 1) * width)
  for (let i = n - 1; i >= 0; i--) for (let j = m - 1; j >= 0; j--) {
    lcs[i * width + j] = sa[i] === sb[j] ? lcs[(i + 1) * width + j + 1] + 1 : Math.max(lcs[(i + 1) * width + j], lcs[i * width + j + 1])
  }
  const ma: [number, number][] = [], mb: [number, number][] = []
  let shared = 0, i = 0, j = 0
  while (i < n || j < m) {
    if (i < n && j < m && sa[i] === sb[j]) {
      if (a[wa[i]] !== ' ' && a[wa[i]] !== '\t') shared += wa[i + 1] - wa[i]
      i++; j++
    } else if (j < m && (i === n || lcs[i * width + j + 1] >= lcs[(i + 1) * width + j])) { span(mb, wb[j], wb[j + 1]); j++ }
    else { span(ma, wa[i], wa[i + 1]); i++ }
  }
  if (shared * 3 < Math.max(inked(a), inked(b))) return
  if (ma.length) del.marks = ma
  if (mb.length) add.marks = mb
}

/** Where a run of removed lines is followed by as many added ones, each pair is compared word by word. */
export function wordMarks(rows: DiffRow[]) {
  const budget = { cells: MAX_WORD_CELLS }
  let i = 0
  while (i < rows.length) {
    if (rows[i].kind !== 'del') { i++; continue }
    let dels = 0, adds = 0
    while (rows[i + dels]?.kind === 'del') dels++
    while (rows[i + dels + adds]?.kind === 'add') adds++
    if (dels === adds && dels <= MAX_PAIRED_LINES) for (let k = 0; k < dels; k++) markPair(rows[i + k], rows[i + dels + k], budget)
    i += dels + adds
  }
}

/** A row's text in pieces to draw: each with its syntax colour and whether it is a changed word. */
export interface Piece { text: string; color?: string; mark?: boolean }

export function pieces(row: DiffRow, tokens: ThemedToken[] | null | undefined): Piece[] {
  const base: Piece[] = tokens?.length ? tokens.map((t) => ({ text: t.content, color: t.color })) : [{ text: row.text }]
  const marks = row.marks
  if (!marks?.length) return base
  const out: Piece[] = []
  let at = 0
  for (const p of base) {
    // Cut the piece where a mark starts or ends.
    let from = 0
    while (from < p.text.length) {
      const pos = at + from
      const inside = marks.find(([s, e]) => pos >= s && pos < e)
      const next = inside ? inside[1] : Math.min(...marks.map(([s]) => s).filter((s) => s > pos), at + p.text.length)
      const to = Math.min(p.text.length, next - at)
      out.push({ text: p.text.slice(from, to), color: p.color, mark: !!inside })
      from = to
    }
    at += p.text.length
  }
  return out
}
