/**
 * A file change as rows to draw (the app's DiffModel.kt). The server sends unified hunks (docs/api.md, Tool calls),
 * so nothing is diffed here. Colours: each hunk is coloured as two pieces of continuous code, its new side
 * (unchanged and added lines) and its old side (removed lines), so a line inside a multi-line string or comment
 * comes out right; a side nothing is drawn from is skipped. The changed words inside a line replaced by one other
 * line are marked (`marks`), and both the rows and their colours are kept for the newest changes, so a change
 * scrolled away and back, or opened full screen, is not worked out again.
 */
import type { ThemedToken } from 'shiki/core'
import { highlight, languageOf } from './highlight'
import { wordMarks } from './diffWords'

export { pieces, type Piece } from './diffWords'

export interface FileDiff { path: string; patch: string; adds: number; dels: number; op?: string; cut?: number; big?: boolean; trimmed?: boolean }
export type RowKind = 'ctx' | 'add' | 'del' | 'gap'
export interface DiffRow {
  kind: RowKind; text: string; no: number; hunk: number
  /** Changed words of a replaced line, as [start, end) offsets into its text. */
  marks?: [number, number][]
}

const HEADER = /^@@(?: -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)?)? @@/
const EXTENSIONS: Record<string, string> = { kts: 'kotlin', mjs: 'javascript', cjs: 'javascript', mts: 'typescript', cts: 'typescript', gradle: 'groovy', h: 'c', hpp: 'cpp', cc: 'cpp' }
const cache = new Map<string, DiffRow[]>()
const coloured = new Map<string, (ThemedToken[] | null)[] | null>()
const KEPT = 48

/** Keeps the newest KEPT entries: a hit moves to the end. */
function remember<T>(map: Map<string, T>, key: string, value: T): T {
  map.delete(key)
  map.set(key, value)
  if (map.size > KEPT) map.delete(map.keys().next().value!)
  return value
}

export function fileName(path: string): string { return path.split('/').pop() ?? path }

/** The grammar for a changed file, by its name. */
export function languageOfFile(path: string): string | null {
  const name = fileName(path).toLowerCase()
  if (name === 'dockerfile' || name === 'makefile') return languageOf(name)
  const ext = name.includes('.') ? name.split('.').pop()! : ''
  return ext ? languageOf(EXTENSIONS[ext] ?? ext) : null
}

export function parseDiff(patch: string): DiffRow[] {
  const hit = cache.get(patch)
  if (hit) return remember(cache, patch, hit)
  const rows: DiffRow[] = []
  let hunk = -1, oldNo = 0, newNo = 0, nextNew = 1
  for (const line of patch.split('\n')) {
    if (!line) continue
    const sign = line[0], text = line.slice(1)
    if (sign === '@') {
      hunk++
      const m = HEADER.exec(line)
      if (m && m[1]) {
        oldNo = Number(m[1]); newNo = Number(m[2])
        const between = newNo - nextNew
        if (between > 0) rows.push({ kind: 'gap', text: `⋯ ${between} unchanged ${between === 1 ? 'line' : 'lines'}`, no: 0, hunk })
      } else {
        oldNo = newNo = 0
        if (hunk > 0) rows.push({ kind: 'gap', text: '⋯', no: 0, hunk })
      }
    } else if (hunk < 0) {
      continue
    } else if (sign === ' ') {
      rows.push({ kind: 'ctx', text, no: newNo, hunk })
      if (oldNo) oldNo++
      if (newNo) nextNew = ++newNo
    } else if (sign === '-') {
      rows.push({ kind: 'del', text, no: oldNo, hunk })
      if (oldNo) oldNo++
    } else if (sign === '+') {
      rows.push({ kind: 'add', text, no: newNo, hunk })
      if (newNo) nextNew = ++newNo
    }
  }
  wordMarks(rows)
  return remember(cache, patch, rows)
}

/** Tokens for every row (null for a row left plain), or null when the file's language is not known. */
export function colouredDiff(patch: string, path: string, dark: boolean): (ThemedToken[] | null)[] | null | undefined {
  return coloured.get(`${dark ? 1 : 0}${languageOfFile(path)}\n${patch}`)
}

/** Tokens for every row (null for a row left plain), or null when the file's language is not known; kept by patch. */
export async function colourDiff(patch: string, path: string, dark: boolean): Promise<(ThemedToken[] | null)[] | null> {
  const lang = languageOfFile(path)
  if (!lang) return null
  const key = `${dark ? 1 : 0}${lang}\n${patch}`
  const hit = coloured.get(key)
  if (hit !== undefined) return remember(coloured, key, hit)
  const result = await colourRows(parseDiff(patch), lang, dark)
  return remember(coloured, key, result)
}

async function colourRows(rows: DiffRow[], lang: string, dark: boolean): Promise<(ThemedToken[] | null)[] | null> {
  const out: (ThemedToken[] | null)[] = rows.map(() => null)
  let from = 0
  while (from < rows.length) {
    let to = from
    while (to < rows.length && rows[to].hunk === rows[from].hunk) to++
    const at = (kinds: RowKind[]) => { const found: number[] = []; for (let r = from; r < to; r++) if (kinds.includes(rows[r].kind)) found.push(r); return found }
    const adds = at(['add']).length > 0, dels = at(['del']).length > 0
    for (const old of [false, true]) {
      if (old ? !dels : dels && !adds) continue
      const side = at(old ? ['ctx', 'del'] : ['ctx', 'add'])
      if (!side.length) continue
      const lines = await highlight(side.map((r) => rows[r].text).join('\n'), lang, dark)
      if (!lines) return null
      // With both sides coloured, unchanged lines take the new side's colours.
      side.forEach((r, i) => { if (!old || rows[r].kind === 'del' || !adds) out[r] = lines[i] ?? null })
    }
    from = to
  }
  return out
}
