/**
 * Pictures an agent hands back, shown where its reply names them (the app's data/Pictures.kt and ui/Pictures.kt, same
 * rules). The server lists a turn's files at its end (`turn_end`, docs/api.md); each picture goes to the last reply of
 * the turn that names it outside a code block, and in that reply:
 *  - a line that is only its path (or a Markdown image of it) becomes the picture;
 *  - else, after a line that ends with its path, the picture follows that line;
 *  - else it follows the paragraph, heading, list item text or table that names it.
 * Named more than once, a line of its own wins, then the first place. What no reply names stays under the reply.
 */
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

/** Splits a finished turn's files: the pictures each reply shows itself (by its key), and the rest. */
export function assignPictures(replies: { key: string; text: string }[], files: FileRef[]): { placed: Map<string, FileRef[]>; rest: FileRef[] } {
  const placed = new Map<string, FileRef[]>()
  const pictures = files.filter(showsInline)
  if (!pictures.length) return { placed, rest: files }
  const paths = pictures.map((f) => f.path)
  const home = new Map<number, string>()
  for (const { key, text } of replies) for (const { n } of namedIn(withoutFences(text), paths)) home.set(n, key)
  for (const [n, key] of [...home].sort((a, b) => a[0] - b[0])) placed.set(key, [...(placed.get(key) ?? []), pictures[n]])
  return { placed, rest: files.filter((f) => !home.has(pictures.indexOf(f))) }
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

/** One line of a paragraph (or of a list item's own text): what it names, and which of those pictures it shows. */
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

/** The breaks around a picture's place, which would leave empty lines beside it. */
function trimBreaks(nodes: any[]): any[] {
  const empty = (n: any) => n && ((n.type === 'text' && !n.value.trim()) || (n.type === 'element' && n.tagName === 'br'))
  let a = 0
  let b = nodes.length
  while (a < b && empty(nodes[a])) a++
  while (b > a && empty(nodes[b - 1])) b--
  return nodes.slice(a, b)
}

const figure = (shows: number[]) => ({ type: 'element', tagName: 'figure', properties: { dataPictures: shows.join(',') }, children: [] })

/**
 * Puts the pictures at [paths] into a reply's tree, as `<figure data-pictures="0,1">` (indexes in [paths]). Runs after
 * the note parts got their ids, which stay: a paragraph with a picture among its lines is still one part.
 */
export function rehypePictures(paths: string[]) {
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

    for (const unit of units) {
      if (!unit.lines.some((l) => l.shows.length)) continue
      const { parent, nodes } = unit
      const p = !unit.whole && nodes[0].tagName === 'p' ? nodes[0] : null
      // The unit again, as runs of text and groups of pictures.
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
        // Only the paragraph and what follows it: it keeps its id. Pictures among its lines: they are inside the part.
        else if (split.length === 2 && split[0].tagName === 'p') made = [{ ...split[0], properties: p.properties }, split[1]]
        else made = [{ type: 'element', tagName: 'div', properties: p.properties, children: split }]
      }
      parent.children.splice(parent.children.indexOf(nodes[0]), nodes.length, ...made)
    }
    if (left.length) tree.children.push(figure(left))
  }
}

/** What a note on a handed-back file quotes: the agent reads its path; [shownQuote] shows the kind and name. */
export const fileQuote = (f: FileRef) => `${showsInline(f) ? 'Picture' : 'File'} ${f.name}: ${f.path}`
