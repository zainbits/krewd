/**
 * Files an agent hands back, shown where its reply names them (the app's data/Handed.kt and ui/PlacedFiles.kt, same
 * rules). The server lists a turn's files at its end (`turn_end`, docs/api.md); each goes to the last reply of the turn
 * that names it outside a code block, and in that reply:
 *  - a line that is only its path (or a Markdown image of it) becomes its preview;
 *  - else, after a line that ends with its path, the preview follows that line;
 *  - else it follows the paragraph, heading, list item text or table that names it.
 * Named more than once, a line of its own wins, then the first place. Previews in a row are one group, and so are those
 * of a list: in its place when it has nothing but paths, after it when it names files that are no pictures. Every other
 * mention in the turn's replies is a link that opens the file. What no reply names stays under the reply, small.
 */
import { fileKind, typeName } from './chatFiles.ts'
import { bytes } from './format.ts'
import type { FileRef } from './models'

const IMAGE = /\.(png|jpe?g|gif|webp|avif|bmp)$/i
export const isPicture = (f: { name: string; mime?: string | null }) => IMAGE.test(f.name) || !!f.mime?.startsWith('image/')
/** Handed-back files Krewd shows as pictures (the app's showsInline): images small enough to fetch by themselves. */
const HANDED_IMAGE_MAX = 40 * 1024 * 1024
export const showsInline = (f: FileRef) => isPicture(f) && (f.size ?? 0) <= HANDED_IMAGE_MAX

/** How the server finds paths in a reply (files.py, PATH_RE and TRAILING). */
const PATH = /(?<![\w/~.])~?\/[^\s`'"<>()[\]{}|*]+/g
const TRAILING = /[.,;:!?]+$/
const WORDS = /[\p{L}\p{N}]/u

/** Whether [written], as it stands in a reply, is [path] (the server resolves `~`). */
const names = (written: string, path: string) => written === path || (written.startsWith('~/') && path.endsWith(written.slice(1)))

interface Named { n: number; start: number; end: number }
function namedIn(text: string, paths: string[]): Named[] {
  const out: Named[] = []
  for (const m of text.matchAll(PATH)) {
    const written = m[0].replace(TRAILING, '')
    const n = paths.findIndex((p) => names(written, p))
    if (n >= 0) out.push({ n, start: m.index, end: m.index + written.length })
  }
  return out
}

/** Splits a finished turn's files: those each reply shows itself (by its key), those it names, and the rest. */
export function assignFiles(replies: { key: string; text: string }[], files: FileRef[]): { placed: Map<string, FileRef[]>; named: Map<string, FileRef[]>; rest: FileRef[] } {
  const placed = new Map<string, FileRef[]>()
  const named = new Map<string, FileRef[]>()
  const paths = files.map((f) => f.path)
  const home = new Map<number, string>()
  if (files.length) for (const { key, text } of replies) {
    const here = new Set(namedIn(withoutFences(text), paths).map((x) => x.n))
    for (const n of here) home.set(n, key)
    if (here.size) named.set(key, [...here].sort((a, b) => a - b).map((n) => files[n]))
  }
  for (const [n, key] of [...home].sort((a, b) => a[0] - b[0])) placed.set(key, [...(placed.get(key) ?? []), files[n]])
  return { placed, named, rest: files.filter((_, n) => !home.has(n)) }
}

/** How a file shows in the chat: a card with a picture of it or its first words, or a row with its name. */
export type Look = 'picture' | 'video' | 'pdf' | 'page' | 'text' | 'sound' | 'app' | 'file'
const WORDY = /\.(md|markdown|txt|csv|tsv|log|srt|vtt|json|ya?ml|toml|ini|xml|patch|diff|py|ts|tsx|js|jsx|kt|kts|java|sh|sql|css|c|h|cpp|go|rs)$/i
export function lookOf(f: FileRef): Look {
  if (showsInline(f)) return 'picture'
  const kind = fileKind(f.name)
  if (kind === 'video' || kind === 'pdf' || kind === 'page' || kind === 'sound') return kind
  if (kind === 'app') return /\.apk$/i.test(f.name) ? 'app' : 'file'
  return WORDY.test(f.name) ? 'text' : 'file'
}
/** What the server knows of a file (`GET /api/files/about`); what it could not read is left out. */
export interface FileAbout extends FileRef {
  version: string
  width?: number
  height?: number
  seconds?: number
  /** A sound's wave, heights from 0 to 100. */
  bars?: number[]
  pages?: number
  /** A text's first words, a web page's title, an app's name and version, a zip's files. */
  peek?: string
  title?: string
  label?: string
  app_version?: string
  entries?: number
}

/** "0:42", "1:02:09" */
export function clock(seconds: number): string {
  const s = Math.max(0, Math.round(seconds))
  const two = (n: number) => String(n).padStart(2, '0')
  return s < 3600 ? `${Math.floor(s / 60)}:${two(s % 60)}` : `${Math.floor(s / 3600)}:${two(Math.floor(s / 60) % 60)}:${two(s % 60)}`
}

const KIND_WORDS: Partial<Record<Look, string>> = { picture: 'Picture', video: 'Video', page: 'Web page', sound: 'Sound', app: 'App' }
/** The line under a file's name: "Video · 0:42 · 9.3 MB". */
export function fileWords(f: FileRef, about: FileAbout | null): string {
  const size = about?.size ?? f.size
  const count = (n: number | undefined, one: string) => (n ? `${n} ${one}${n === 1 ? '' : 's'}` : '')
  return [
    /\.(md|markdown)$/i.test(f.name) ? 'Markdown' : KIND_WORDS[lookOf(f)] ?? typeName(f.name),
    about?.seconds ? clock(about.seconds) : '', count(about?.pages, 'page'), count(about?.entries, 'file'), size === undefined ? '' : bytes(size),
  ].filter(Boolean).join(' · ')
}

const ROWS = new Set<Look>(['sound', 'app', 'file'])

/** A group's previews, by their place in it: rows of the full width, one large card, tiles two in a row. [more] are left
 *  out: they are in the chat's Files. */
export interface Arranged { rows: number[]; rowsFirst: boolean; large: number | null; tiles: number[]; more: number }
export function arrange(looks: Look[]): Arranged {
  const rows = looks.flatMap((l, i) => (ROWS.has(l) ? [i] : []))
  const cards = looks.flatMap((l, i) => (ROWS.has(l) ? [] : [i]))
  const shownRows = rows.length > 5 ? rows.slice(0, 4) : rows
  const large = cards.length % 2 === 1 || cards.length > 6 ? cards[0] : null
  // With the large one, three tiles and the place that says how many more.
  const tiles = cards.length > 6 ? cards.slice(1, 4) : cards.slice(large === null ? 0 : 1)
  const cardsShown = tiles.length + (large === null ? 0 : 1)
  return { rows: shownRows, rowsFirst: rows[0] === 0, large, tiles, more: looks.length - shownRows.length - cardsShown }
}

function withoutFences(text: string): string {
  let fence: string | null = null
  return text.split('\n').filter((line) => {
    const mark = /^\s*(?:[-*+>]\s+)*(```+|~~~+)/.exec(line)?.[1]
    if (fence !== null) {
      if (mark?.startsWith(fence)) fence = null
      return false
    }
    if (mark) fence = mark
    return !mark
  }).join('\n')
}

const BLOCKS = new Set(['p', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'ul', 'ol', 'li', 'table', 'pre', 'blockquote', 'hr', 'div', 'section'])
const isBlock = (node: any) => node.type === 'element' && BLOCKS.has(node.tagName)

/** A node's text, with the local path a link or an image points at. */
function textOf(node: any): string {
  if (node.type === 'text') return node.value
  if (node.type !== 'element') return ''
  const inner = (node.children ?? []).map(textOf).join('')
  const url = node.tagName === 'img' ? node.properties?.src : node.tagName === 'a' ? node.properties?.href : null
  if (typeof url !== 'string' || !/^~?\//.test(url)) return inner
  let path = url
  try { path = decodeURI(url) } catch { /* not encoded: as it is */ }
  return inner.includes(path) ? inner : `${inner} ${path} `
}

/** One line of a paragraph (or of a list item's own text): what it names, and which of those files it shows. */
interface Line { nodes: any[]; named: Named[]; alone: boolean; ends: boolean; shows: number[] }
/** A run of lines, or a whole table: `at` are its nodes in `parent`. */
interface Unit { parent: any; nodes: any[]; lines: Line[]; whole: boolean }

function lineOf(nodes: any[], paths: string[]): Line {
  const text = nodes.map(textOf).join('')
  const named = namedIn(text, paths)
  let rest = ''
  let from = 0
  for (const x of named) { rest += text.slice(from, x.start); from = x.end }
  return { nodes, named, alone: named.length > 0 && !WORDS.test(rest + text.slice(from)), ends: named.length > 0 && !WORDS.test(text.slice(from)), shows: [] }
}

function linesOf(nodes: any[], paths: string[]): Line[] {
  const lines: any[][] = [[]]
  for (const node of nodes) {
    if (node.type === 'text' && node.value.includes('\n')) {
      node.value.split('\n').forEach((value: string, i: number) => {
        if (i) { lines[lines.length - 1].push({ type: 'text', value: '\n' }); lines.push([]) }
        if (value) lines[lines.length - 1].push({ type: 'text', value })
      })
    } else lines[lines.length - 1].push(node)
  }
  return lines.map((l) => lineOf(l, paths))
}

/** The breaks around a preview's place, which would leave empty lines beside it. */
function trimBreaks(nodes: any[]): any[] {
  const empty = (n: any) => n && ((n.type === 'text' && !n.value.trim()) || (n.type === 'element' && n.tagName === 'br'))
  let a = 0
  let b = nodes.length
  while (a < b && empty(nodes[a])) a++
  while (b > a && empty(nodes[b - 1])) b--
  return nodes.slice(a, b)
}

const figure = (shows: number[]) => ({ type: 'element', tagName: 'figure', properties: { dataFiles: shows.join(',') }, children: [] })

/**
 * Puts the files at [paths] into a reply's tree, as `<figure data-files="0,1">` (indexes in [paths]). Runs after
 * the note parts got their ids, which stay: a paragraph with a preview among its lines is still one part.
 */
export function rehypeFiles(paths: string[]) {
  return (tree: any) => {
    const units: Unit[] = []
    const visit = (parent: any) => {
      let run: any[] = []
      const flush = () => {
        if (run.length) units.push({ parent, nodes: run, lines: linesOf(run, paths), whole: false })
        run = []
      }
      for (const node of parent.children ?? []) {
        if (!isBlock(node)) { run.push(node); continue }
        flush()
        if (node.tagName === 'pre' || node.tagName === 'hr') continue
        if (node.tagName === 'p') units.push({ parent, nodes: [node], lines: linesOf(node.children, paths), whole: false })
        else if (node.tagName === 'table' || /^h\d$/.test(node.tagName)) units.push({ parent, nodes: [node], lines: [lineOf([node], paths)], whole: true })
        else visit(node)
      }
      flush()
    }
    visit(tree)

    const lines = units.flatMap((u) => u.lines.map((line) => ({ line, alone: line.alone && !u.whole })))
    const left: number[] = []
    paths.forEach((_, n) => {
      const at = lines.filter((l) => l.line.named.some((x) => x.n === n))
      const best = at.find((l) => l.alone) ?? at[0]
      if (best) best.line.shows.push(n)
      else left.push(n)
    })

    gatherLists(tree, units, paths)

    for (const unit of units) {
      if (!unit.lines.some((l) => l.shows.length)) continue
      const { parent, nodes } = unit
      const p = !unit.whole && nodes[0].tagName === 'p' ? nodes[0] : null
      // The unit again, as runs of text and groups of previews.
      const out: (any[] | number[])[] = []
      const text = (more: any[]) => { const last = out[out.length - 1]; if (last && typeof last[0] !== 'number') last.push(...more as any); else if (more.length) out.push([...more]) }
      const show = (more: number[]) => {
        while (out.length && typeof out[out.length - 1][0] !== 'number' && !trimBreaks(out[out.length - 1]).length) out.pop()
        const last = out[out.length - 1]
        if (last && typeof last[0] === 'number') last.push(...more as any)
        else out.push([...more])
      }
      const after: number[] = []
      for (const line of unit.lines) {
        const shows = [...line.shows].sort((a, b) => line.named.findIndex((x) => x.n === a) - line.named.findIndex((x) => x.n === b))
        const replaced = shows.length > 0 && line.alone && !unit.whole && line.named.every((x) => shows.includes(x.n))
        if (!replaced) text(line.nodes)
        if (!shows.length) continue
        if (!unit.whole && (replaced || line.ends)) show(shows)
        else after.push(...shows)
      }
      if (after.length) show(after)
      const parts = out.map((x) => (typeof x[0] === 'number' ? figure(x as number[]) : trimBreaks(x))).filter((x) => !Array.isArray(x) || x.length)
      let made: any[]
      if (!p) made = parts.flat()
      else {
        const split = parts.map((x) => (Array.isArray(x) ? { ...p, properties: {}, children: x } : x))
        if (split.length === 1) made = split
        // Only the paragraph and what follows it: it keeps its id. Previews among its lines: they are inside the part.
        else if (split.length === 2 && split[0].tagName === 'p') made = [{ ...split[0], properties: p.properties }, split[1]]
        else made = [{ type: 'element', tagName: 'div', properties: p.properties, children: split }]
      }
      parent.children.splice(parent.children.indexOf(nodes[0]), nodes.length, ...made)
    }
    if (left.length) tree.children.push(figure(left))
    joinFigures(tree)
  }
}

/** The previews of a list that names several files, together: see the rules above. Takes them from its lines. */
function gatherLists(parent: any, units: Unit[], paths: string[]) {
  for (const list of [...(parent.children ?? [])]) {
    if (list.type !== 'element') continue
    if (list.tagName === 'ul' || list.tagName === 'ol') {
      const items = list.children.filter((x: any) => x.tagName === 'li')
      const own = units.filter((u) => items.includes(u.parent))
      const showing = own.filter((u) => u.lines.some((l) => l.shows.length))
      const shows = showing.flatMap((u) => u.lines.flatMap((l) => l.shows))
      const bare = items.length === own.length && own.every((u) => u.lines.every((l) => l.alone && l.shows.length > 0 && l.named.every((x) => l.shows.includes(x.n))))
        && items.every((li: any) => !li.children.some((x: any) => x.tagName === 'ul' || x.tagName === 'ol'))
      if (showing.length > 1 && (bare || shows.some((n) => !IMAGE.test(paths[n])))) {
        for (const u of own) for (const l of u.lines) l.shows = []
        const at = parent.children.indexOf(list)
        parent.children.splice(bare ? at : at + 1, bare ? 1 : 0, figure(shows))
        if (bare) continue
      }
    }
    gatherLists(list, units, paths)
  }
}

/** Previews with nothing between them are one group. */
function joinFigures(parent: any) {
  const out: any[] = []
  for (const node of parent.children ?? []) {
    let last = out.length - 1
    while (last >= 0 && out[last].type === 'text' && !out[last].value.trim()) last--
    if (node.properties?.dataFiles && out[last]?.properties?.dataFiles) {
      out.splice(last + 1)
      out[last] = figure(`${out[last].properties.dataFiles},${node.properties.dataFiles}`.split(',').map(Number))
      continue
    }
    joinFigures(node)
    out.push(node)
  }
  if (parent.children) parent.children = out
}

/** Makes every mention of the files at [paths] in a reply's words and inline code a link, `<a data-file="0">`. */
export function rehypeFileLinks(paths: string[]) {
  return (tree: any) => {
    const link = (n: number, children: any[]) => ({ type: 'element', tagName: 'a', properties: { dataFile: String(n) }, children })
    const visit = (parent: any) => {
      parent.children = (parent.children ?? []).flatMap((node: any) => {
        if (node.type === 'element') {
          if (node.tagName === 'code') {
            const [one, ...others] = namedIn(textOf(node), paths)
            // Only code that is the path itself: a command with a path in it stays a command.
            return one && !others.length && one.start === 0 && one.end === textOf(node).length ? [link(one.n, [node])] : [node]
          }
          if (node.tagName !== 'a' && node.tagName !== 'pre') visit(node)
          return [node]
        }
        if (node.type !== 'text') return [node]
        const out: any[] = []
        let from = 0
        for (const x of namedIn(node.value, paths)) {
          if (x.start > from) out.push({ type: 'text', value: node.value.slice(from, x.start) })
          out.push(link(x.n, [{ type: 'text', value: node.value.slice(x.start, x.end) }]))
          from = x.end
        }
        if (!from) return [node]
        if (from < node.value.length) out.push({ type: 'text', value: node.value.slice(from) })
        return out
      })
    }
    visit(tree)
  }
}

/** What a note on a handed-back file quotes: the agent reads its path; [shownQuote] shows the kind and name. */
export const fileQuote = (f: FileRef) => `${showsInline(f) ? 'Picture' : 'File'} ${f.name}: ${f.path}`
