/**
 * Agents' replies: Markdown (GitHub flavour) drawn as React elements, never as HTML from the reply. Links open in a
 * new tab without the referrer; krewd://chat/<id> links open that chat here; remote images are not loaded (shown
 * as links). Chat ids in a reply read as the chat's title. A reply still being written is split into blocks, so
 * only the last one is parsed again as words arrive.
 */
import { memo, useEffect, useMemo, useState, type ReactNode } from 'react'
import ReactMarkdown, { type Components } from 'react-markdown'
import remarkGfm from 'remark-gfm'
import type { ThemedToken } from 'shiki/core'
import { highlight, languageOf } from '../lib/highlight'
import { renderMermaid } from '../lib/mermaid'
import { store, useStore } from '../lib/store'
import { Copy, Check, TextAlignLeft, Code as CodeIcon, ArrowsOut } from '@phosphor-icons/react'
import { openLightbox } from './Lightbox'
import { navigate } from './nav'
import { Button, IconButton } from './kit'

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
        <button className="mermaid-pic" onClick={() => openLightbox([{ src: url, name: 'diagram.svg' }], 0)} title="Open large">
          <img src={url} alt="Diagram" />
        </button>
      ) : <div className="mermaid-wait">Drawing the diagram…</div>}
      <figcaption>
        <Button variant="link" onClick={() => setShowCode(true)}><CodeIcon /> Code</Button>
        {url && <Button variant="link" onClick={() => openLightbox([{ src: url, name: 'diagram.svg' }], 0)}><ArrowsOut /> Open</Button>}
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

const components = (closed: boolean): Components => ({
  a: ({ href, children }) => <Link href={href}>{children}</Link>,
  img: ({ src, alt }) => (src ? <a href={String(src)} target="_blank" rel="noopener noreferrer">[image: {alt || src}]</a> : null),
  pre: ({ children }) => {
    const child: any = Array.isArray(children) ? children[0] : children
    const className: string = child?.props?.className ?? ''
    const label = /language-(\S+)/.exec(className)?.[1] ?? null
    const code = textOf(child?.props?.children).replace(/\n$/, '')
    if (label === 'mermaid' && closed) return <MermaidBlock source={code} />
    return <CodeBlock code={code} label={label} />
  },
  table: ({ children }) => <div className="table-wrap"><table>{children}</table></div>,
})

const Block = memo(function Block({ text, closed }: { text: string; closed: boolean }) {
  return <ReactMarkdown remarkPlugins={[remarkGfm]} urlTransform={urlTransform} components={components(closed)}>{text}</ReactMarkdown>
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

export function Markdown({ text, live = false }: { text: string; live?: boolean }) {
  const titles = useChatTitles()
  const shown = useMemo(() => linkChats(text, titles), [text, titles])
  if (!live) return <div className="md"><Block text={shown} closed /></div>
  const parts = blocks(shown)
  return (
    <div className="md">
      {parts.map((b, i) => <Block key={i} text={b} closed={i < parts.length - 1} />)}
    </div>
  )
}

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
