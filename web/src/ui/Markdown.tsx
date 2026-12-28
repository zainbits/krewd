/**
 * Agents' replies: Markdown (GitHub flavour) drawn as React elements, never as HTML from the reply. Links open in a
 * new tab without the referrer; krewd://chat/<id> links open that chat here; remote images are not loaded (shown
 * as links). Chat ids in a reply read as the chat's title. A reply still being written is split into blocks, so
 * only the last one is parsed again as words arrive. The owner's own messages are Markdown too ([TypedMarkdown]).
 */
import { createContext, memo, useContext, useEffect, useMemo, useState, type ReactNode } from 'react'
import ReactMarkdown, { type Components } from 'react-markdown'
import remarkGfm from 'remark-gfm'
import type { ThemedToken } from 'shiki/core'
import { highlight, languageOf } from '../lib/highlight'
import { renderMermaid } from '../lib/mermaid'
import type { FileRef } from '../lib/models'
import { noteTags } from '../lib/noteTags'
import { rehypeFileLinks, rehypeFiles } from '../lib/handed'
import { store, useStore } from '../lib/store'
import { remarkTyped, typedMarkdown } from '../lib/typed'
import { Copy, Check, TextAlignLeft, Code as CodeIcon, ArrowsOut } from '@phosphor-icons/react'
import { openLightbox } from './Lightbox'
import { HandedGroup, openFile } from './Handed'
import { navigate } from './nav'
import { Button, IconButton, PopCard, Popover } from './kit'

const UUID = '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'
const CHAT_ID = new RegExp(`krewd://chat/(${UUID})|\`(${UUID})\`|(?<![\\w/(\\[-])(${UUID})(?![\\w-])`, 'gi')

/** Chat ids the agent named, as links with the chat's title (outside code). */
export function linkChats(text: string, titles: Map<string, string>): string {
  if (!titles.size || !/[0-9a-f]{8}-/i.test(text)) return text
  return text
    .split(/(```[\s\S]*?(?:```|$))/)
    .map((part, i) =>
      i % 2 === 1 ? part : part.replace(CHAT_ID, (m, a, b, c, offset: number, whole: string) => {
        const id = (a ?? b ?? c).toLowerCase()
        const title = titles.get(id)
        if (!title) return m
        if (a && whole.slice(Math.max(0, offset - 2), offset) === '](') return m // already a Markdown link
        return `[${title.replace(/[[\]]/g, '')}](krewd://chat/${id})`
      }),
    )
    .join('')
}

const urlTransform = (url: string) => (/^(https?:|mailto:|krewd:\/\/chat\/)/i.test(url) ? url : '')

function Link({ href, children }: { href?: string; children?: ReactNode }) {
  if (!href) return <span>{children}</span>
  const chat = /^krewd:\/\/chat\/([0-9a-f-]{36})/i.exec(href)
  if (chat) {
    return (
      <a href={`/chat/${chat[1]}`} className="chat-link" onClick={(e) => { e.preventDefault(); navigate(`/chat/${chat[1]}`) }}>
        {children}
      </a>
    )
  }
  return <a href={href} target="_blank" rel="noopener noreferrer">{children}</a>
}

function Tokens({ lines }: { lines: ThemedToken[][] }) {
  return (
    <>
      {lines.map((line, i) => (
        <span key={i} className="code-line">
          {line.map((t, j) => <span key={j} style={t.color ? { color: t.color } : undefined}>{t.content}</span>)}
          {'\n'}
        </span>
      ))}
    </>
  )
}

export function CodeBlock({ code, label }: { code: string; label?: string | null }) {
  const lang = languageOf(label)
  const dark = useDark()
  const [lines, setLines] = useState<ThemedToken[][] | null>(null)
  const [copied, setCopied] = useState(false)
  const wrap = useStore((s) => s.prefs.code_wrap === true)
  useEffect(() => {
    let live = true
    setLines(null)
    if (!lang) return
    const t = setTimeout(() => {
      highlight(code, lang, dark).then((r) => live && setLines(r)).catch((e) => console.warn('highlight failed', lang, e))
    }, 60)
    return () => { live = false; clearTimeout(t) }
  }, [code, lang, dark])
  const copy = async () => {
    await navigator.clipboard.writeText(code)
    setCopied(true)
    setTimeout(() => setCopied(false), 1500)
  }
  return (
    <div className="code-block">
      <div className="code-head">
        <span>{label || 'text'}</span>
        <span className="grow" />
        <IconButton size="s" label={wrap ? 'Do not wrap lines' : 'Wrap lines'} onClick={() => store.setPref('code_wrap', !wrap)}>
          <TextAlignLeft weight={wrap ? 'fill' : 'regular'} />
        </IconButton>
        <IconButton size="s" label="Copy" onClick={copy}>{copied ? <Check /> : <Copy />}</IconButton>
      </div>
      <pre className={wrap ? 'wrap' : ''}><code>{lines ? <Tokens lines={lines} /> : code}</code></pre>
    </div>
  )
}

export function MermaidBlock({ source }: { source: string }) {
  const [url, setUrl] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [showCode, setShowCode] = useState(false)
  const dark = useDark()
  const theme = useStore((s) => s.prefs.theme_scheme)
  useEffect(() => {
    let live = true
    setError(null)
    renderMermaid(source).then((u) => live && setUrl(u)).catch((e) => live && setError(String(e?.message ?? e)))
    return () => { live = false }
  }, [source, dark, theme])
  if (error || showCode) {
    return (
      <div>
        {error && <div className="notice error">This diagram could not be drawn: {error}</div>}
        {showCode && <Button variant="link" onClick={() => setShowCode(false)}>Show the diagram</Button>}
        <CodeBlock code={source} label="mermaid" />
      </div>
    )
  }
  return (
    <figure className="mermaid">
      {url ? (
        <button className="mermaid-pic" onClick={() => openLightbox([{ src: url, name: 'diagram.svg', themed: true }], 0)} title="Open large">
          <img src={url} alt="Diagram" />
        </button>
      ) : <div className="mermaid-wait">Drawing the diagram…</div>}
      <figcaption>
        <Button variant="link" onClick={() => setShowCode(true)}><CodeIcon /> Code</Button>
        {url && <Button variant="link" onClick={() => openLightbox([{ src: url, name: 'diagram.svg', themed: true }], 0)}><ArrowsOut /> Open</Button>}
      </figcaption>
    </figure>
  )
}

function textOf(node: ReactNode): string {
  if (typeof node === 'string' || typeof node === 'number') return String(node)
  if (Array.isArray(node)) return node.map(textOf).join('')
  if (node && typeof node === 'object' && 'props' in node) return textOf((node as any).props.children)
  return ''
}

/** The handed-back files the reply shows where it names them (rehypeFiles puts a figure in each place), and all it names. */
interface HandedBack { shows: FileRef[]; names: FileRef[] }
const NO_FILES: FileRef[] = []
const Handed = createContext<HandedBack>({ shows: NO_FILES, names: NO_FILES })
function Placed(props: { children?: ReactNode }) {
  const { shows } = useContext(Handed)
  const ids = String((props as any)['data-files'] ?? '').split(',').map(Number).filter((n) => shows[n])
  return ids.length ? <HandedGroup files={ids.map((n) => shows[n])} ids={ids} /> : null
}
function FileMention({ n, children }: { n: number; children: ReactNode }) {
  const file = useContext(Handed).names[n]
  if (!file) return <>{children}</>
  return <a href="#" title={`Open ${file.name}`} onClick={(e) => { e.preventDefault(); openFile(file) }}>{children}</a>
}
const pathsOf = (files: FileRef[]) => files.map((f) => f.path).join('\n')

/** What a message of the owner's shows for a file or chat placed in its text, and its name where only words fit. */
export interface TypedRefs { show: (kind: 'file' | 'chat', n: number) => ReactNode; nameOf: (kind: 'file' | 'chat', n: number) => string }
const Refs = createContext<TypedRefs | null>(null)

/** The margin notes a reply answers: how many, and each one's card. Where it writes their number, it is a button. */
export interface Answers { count: number; show: (n: number) => ReactNode }
const Answered = createContext<Answers | null>(null)
function NoteNumber({ n }: { n: number }) {
  const answers = useContext(Answered)
  const [open, setOpen] = useState(false)
  if (!answers) return <>[{n}]</>
  return (
    <Popover open={open} onClose={() => setOpen(false)} placement="up-start" trigger={
      // The brackets are there for a copy and for a note on this part, not for the eye.
      <button type="button" className="note-num ref" aria-label={`Your note ${n}`} aria-expanded={open} onClick={() => setOpen(!open)}><i>[</i>{n}<i>]</i></button>
    }><PopCard label={`Your note ${n}`}>{answers.show(n)}</PopCard></Popover>
  )
}

/** Puts a button in the place of each note number in a reply's words (lib/noteTags), outside code and links. */
function rehypeNoteTags(count: number) {
  return (tree: any) => {
    const visit = (parent: any) => {
      parent.children = (parent.children ?? []).flatMap((node: any) => {
        if (node.type === 'element') { if (!['a', 'code', 'pre'].includes(node.tagName)) visit(node); return [node] }
        if (node.type !== 'text') return [node]
        const out: any[] = []
        let from = 0
        for (const tag of noteTags(node.value, count)) {
          if (tag.start > from) out.push({ type: 'text', value: node.value.slice(from, tag.start) })
          for (const n of tag.notes) out.push({ type: 'element', tagName: 'span', properties: { dataNote: String(n) }, children: [] })
          from = tag.end
        }
        if (!from) return [node]
        if (from < node.value.length) out.push({ type: 'text', value: node.value.slice(from) })
        return out
      })
    }
    visit(tree)
  }
}

function Span({ children, className, ...rest }: { children?: ReactNode; className?: string }) {
  const refs = useContext(Refs)
  const note = Number((rest as any)['data-note'])
  if (note) return <NoteNumber n={note} />
  const ref = /^(file|chat):(\d+)$/.exec(String((rest as any)['data-ref'] ?? ''))
  return ref ? refs?.show(ref[1] as 'file' | 'chat', Number(ref[2])) : <span className={className}>{children}</span>
}

const components = (closed: boolean): Components => ({
  figure: Placed,
  span: Span,
  a: ({ href, children, ...rest }) => {
    const file = (rest as any)['data-file']
    return file === undefined ? <Link href={href}>{children}</Link> : <FileMention n={Number(file)}>{children}</FileMention>
  },
  img: ({ src, alt }) => (src ? <a href={String(src)} target="_blank" rel="noopener noreferrer">[image: {alt || src}]</a> : null),
  pre: ({ children, ...rest }) => {
    const child: any = Array.isArray(children) ? children[0] : children
    const className: string = child?.props?.className ?? ''
    const label = /language-(\S+)/.exec(className)?.[1] ?? null
    const code = textOf(child?.props?.children).replace(/\n$/, '')
    const part = (rest as any)['data-part'] as string | undefined
    const block = label === 'mermaid' && closed ? <MermaidBlock source={code} /> : <CodeBlock code={code} label={label} />
    return part ? <div data-part={part}>{block}</div> : block
  },
  table: ({ children, ...rest }) => {
    const part = (rest as any)['data-part'] as string | undefined
    const table = <div className="table-wrap"><table>{children}</table></div>
    // The part sits outside the sideways scroll, so its note number is not clipped.
    return part ? <div data-part={part}>{table}</div> : table
  },
})

const isList = (node: any) => node?.type === 'element' && (node.tagName === 'ul' || node.tagName === 'ol')

/**
 * Gives each item of [list] its id under [id] (`<id>.<j>`), and the items of lists nested in an item theirs under the
 * item's (`<id>.<j>.<k>`, counted on across all the item's nested lists). The item's own lines note all of it.
 */
function markList(list: any, id: string, from = 0): number {
  let j = from
  for (const li of list.children ?? []) {
    if (li.type !== 'element' || li.tagName !== 'li') continue
    const own = `${id}.${j++}`
    li.properties = { ...li.properties, dataPart: own }
    let k = 0
    for (const child of li.children ?? []) if (isList(child)) k = markList(child, own, k)
  }
  return j
}

/**
 * Marks the parts of a reply that take margin notes, with the phone's ids: `b<i>` for the i-th top-level part,
 * `b<i>.<j>` for each item of a top-level list (the list itself is not one), `b<i>.<j>.<k>` (and deeper) for the items
 * of lists nested in an item (the item's own lines, its head, note the whole item with them), and `b<i>.<j>` for each
 * body row of a table (its head notes the whole table). Notes refer to them as `<item key>#<id>`.
 */
function rehypeNoteParts() {
  return (tree: any) => {
    let i = 0
    for (const node of tree.children ?? []) {
      if (node.type !== 'element') continue
      if (isList(node)) {
        markList(node, `b${i}`)
      } else {
        node.properties = { ...node.properties, dataPart: `b${i}` }
        // A table's body rows take notes one by one (`b<i>.<j>`); its head notes the whole table.
        if (node.tagName === 'table') {
          let j = 0
          for (const body of node.children ?? []) {
            if (body.type !== 'element' || body.tagName !== 'tbody') continue
            for (const tr of body.children ?? []) if (tr.type === 'element' && tr.tagName === 'tr') tr.properties = { ...tr.properties, dataPart: `b${i}.${j++}` }
          }
        }
      }
      i++
    }
  }
}

const Block = memo(function Block({ text, closed, parts = false, shows = '', names = '', noted = 0 }: { text: string; closed: boolean; parts?: boolean; shows?: string; names?: string; noted?: number }) {
  return (
    <ReactMarkdown remarkPlugins={[remarkGfm]} rehypePlugins={[...(parts ? [rehypeNoteParts] : []), ...(shows ? [() => rehypeFiles(shows.split('\n'))] : []), ...(names ? [() => rehypeFileLinks(names.split('\n'))] : []), ...(noted ? [() => rehypeNoteTags(noted)] : [])]} urlTransform={urlTransform} components={components(closed)}>
      {text}
    </ReactMarkdown>
  )
})

/** Splits at blank lines outside code fences. */
function blocks(text: string): string[] {
  const out: string[] = []
  let cur: string[] = []
  let fence: string | null = null
  for (const line of text.split('\n')) {
    const m = /^\s*(```+|~~~+)/.exec(line)
    if (m) fence = fence === null ? m[1] : line.trim().startsWith(fence) ? null : fence
    if (fence === null && line.trim() === '' && cur.length) {
      out.push(cur.join('\n'))
      cur = []
    } else cur.push(line)
  }
  if (cur.length) out.push(cur.join('\n'))
  return out
}


/** [notes]: a finished reply whose parts take margin notes (see rehypeNoteParts). [shows]: files it handed back, shown
 *  where it names them, and [names]: all it names, which are links elsewhere (lib/handed). [answers]: the margin notes it answers. */
export function Markdown({ text, live = false, notes = false, shows = NO_FILES, names = NO_FILES, answers }: { text: string; live?: boolean; notes?: boolean; shows?: FileRef[]; names?: FileRef[]; answers?: Answers }) {
  const titles = useChatTitles()
  const shown = useMemo(() => linkChats(text, titles), [text, titles])
  const handed = useMemo(() => ({ shows, names }), [shows, names])
  if (!live) return <Answered value={answers ?? null}><Handed value={handed}><div className="md"><Block text={shown} closed parts={notes} shows={pathsOf(shows)} names={pathsOf(names)} noted={answers?.count} /></div></Handed></Answered>
  const parts = blocks(shown)
  return (
    <Answered value={answers ?? null}>
      <div className="md">
        {parts.map((b, i) => <Block key={i} text={b} closed={i < parts.length - 1} noted={answers?.count} />)}
      </div>
    </Answered>
  )
}

/** A message the owner sent, or a margin note's text: Markdown that keeps what they typed as they see it (lib/typed). */
export const TypedMarkdown = memo(function TypedMarkdown({ text, refs }: { text: string; refs: TypedRefs }) {
  const titles = useChatTitles()
  const shown = useMemo(() => typedMarkdown(linkChats(text, titles)), [text, titles])
  return (
    <Refs value={refs}>
      <div className="md typed">
        <ReactMarkdown remarkPlugins={[remarkGfm, [remarkTyped, refs]]} urlTransform={urlTransform} components={TYPED_COMPONENTS}>{shown}</ReactMarkdown>
      </div>
    </Refs>
  )
})
const TYPED_COMPONENTS = components(true)

export function useChatTitles(): Map<string, string> {
  const sessions = useStore((s) => s.sessions)
  return useMemo(() => new Map(sessions.map((s) => [s.id, s.title])), [sessions])
}

export function useDark(): boolean {
  const [dark, setDark] = useState(() => document.documentElement.dataset.mode === 'dark')
  useEffect(() => {
    const o = new MutationObserver(() => setDark(document.documentElement.dataset.mode === 'dark'))
    o.observe(document.documentElement, { attributes: true, attributeFilter: ['data-mode'] })
    return () => o.disconnect()
  }, [])
  return dark
}
