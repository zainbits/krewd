/**
 * Files the agents hand back, opened here (the app's FilePreview.kt): Markdown drawn like a reply, text as text,
 * pictures in the viewer, PDF in the browser's own viewer (a new tab; on a phone it goes to the phone's apps), HTML in a
 * sandboxed frame that loads nothing from the network and, until the owner presses Run scripts, no scripts (an opaque origin: nothing in it
 * can reach this page or its keys). A video and a sound play. Anything else downloads.
 */
import { useEffect, useRef, useState, useSyncExternalStore } from 'react'
import { DownloadSimple } from '@phosphor-icons/react'
import { fileKind } from '../lib/chatFiles'
import type { FileRef } from '../lib/models'
import { store } from '../lib/store'
import { hasScripts } from '../lib/preview'
import { ANDROID, IOS, installed } from '../lib/device'
import { usePlayUrl, VideoPlayer } from './Handed'
import { Markdown } from './Markdown'
import { openLightbox } from './Lightbox'
import { Button, Dialog } from './kit'

type Kind = 'markdown' | 'text' | 'image' | 'pdf' | 'html' | 'video' | 'sound'
const MAX_TEXT = 2_000_000

function kindOf(f: FileRef): Kind | null {
  const n = f.name.toLowerCase()
  if (/\.(md|markdown)$/.test(n)) return 'markdown'
  if (/\.(png|jpe?g|gif|webp|avif|bmp|svg)$/.test(n)) return 'image'
  if (n.endsWith('.pdf')) return 'pdf'
  if (/\.html?$/.test(n)) return 'html'
  if (/\.(txt|log|json|csv|tsv|ya?ml|toml|ini|xml|py|ts|js|kt|sh|sql|diff|patch)$/.test(n) || f.mime?.startsWith('text/')) return 'text'
  const kind = fileKind(f.name)
  return kind === 'video' || kind === 'sound' ? kind : null
}

let open: { file: FileRef; path: string; kind: Kind } | null = null
const listeners = new Set<() => void>()
const emit = () => listeners.forEach((f) => f())

export const openPreview = Object.assign(
  async (file: FileRef, path: string) => {
    const kind = kindOf(file)
    if (!kind) return store.download(path, file.name)
    if (kind === 'image') {
      const src = await store.blobUrl(path)
      return openLightbox([{ src, name: file.name }], 0)
    }
    // A phone has no PDF viewer for a new tab here: it is saved or shared, and opens in the phone's own app.
    if (kind === 'pdf' && (ANDROID || (IOS && installed()))) return store.download(path, file.name)
    if (kind === 'pdf') {
      const tab = window.open('about:blank', '_blank')
      const src = await store.blobUrl(path)
      if (tab) tab.location.href = src
      return
    }
    open = { file, path, kind }
    emit()
  },
  { can: (f: FileRef) => kindOf(f) !== null },
)

export function PreviewHost() {
  const state = useSyncExternalStore((f) => { listeners.add(f); return () => listeners.delete(f) }, () => open)
  const [text, setText] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    setText(null)
    setError(null)
    if (!state || state.kind === 'video' || state.kind === 'sound') return
    let live = true
    store.api.fetch('GET', state.path).then(async (r) => {
      const size = Number(r.headers.get('content-length') ?? 0)
      if (size > MAX_TEXT) throw new Error('This file is too big to show here: download it instead.')
      const t = await r.text()
      if (live) setText(t)
    }).catch((e) => live && setError((e as Error).message))
    return () => { live = false }
  }, [state])
  if (!state) return null
  const close = () => { open = null; emit() }
  return (
    <Dialog title={state.file.name} onClose={close} className="preview"
      actions={<Button size="s" icon={<DownloadSimple />} onClick={() => store.download(state.path, state.file.name)}>Download</Button>}>
      {error && <div className="notice error">{error}</div>}
      {(state.kind === 'video' || state.kind === 'sound') && <Plays key={state.file.path} file={state.file} sound={state.kind === 'sound'} />}
      {text === null && !error && state.kind !== 'video' && state.kind !== 'sound' && <div className="muted">Loading…</div>}
      {text !== null && state.kind === 'markdown' && <Markdown text={text} />}
      {text !== null && state.kind === 'text' && <pre className="plain-file">{text}</pre>}
      {text !== null && state.kind === 'html' && <HtmlFile key={state.path} html={text} path={state.path} name={state.file.name} />}
    </Dialog>
  )
}

/** A video or sound opened from a link or the Files page. */
function Plays({ file, sound }: { file: FileRef; sound: boolean }) {
  const { url, ask } = usePlayUrl(file.path)
  useEffect(() => { void ask() }, []) // eslint-disable-line react-hooks/exhaustive-deps
  if (!url) return <div className="muted">Loading…</div>
  return sound ? <audio className="fp-sound" src={url} controls autoPlay aria-label={file.name} /> : <VideoPlayer url={url} name={file.name} />
}

/** Files whose scripts the owner turned on, by path, until this page is loaded again (the app's scriptsOn). */
const scriptsOn = new Set<string>()

function HtmlFile({ html, path, name }: { html: string; path: string; name: string }) {
  const [running, setRunning] = useState(scriptsOn.has(path))
  const run = (on: boolean) => {
    if (on) scriptsOn.add(path)
    else scriptsOn.delete(path)
    setRunning(on)
  }
  return (
    <>
      {hasScripts(html) ? (
        <div className="scripts-bar">
          <span className="grow">{running ? 'Its scripts are running. They cannot reach Krewd or load anything from the internet.' : 'This page has scripts. They are off, so its buttons will not work.'}</span>
          <Button variant="text" onClick={() => run(!running)}>{running ? 'Stop' : 'Run scripts'}</Button>
        </div>
      ) : <div className="small muted">Shown without network loads.</div>}
      {running ? <RunningPage html={html} name={name} /> : <iframe className="html-frame" sandbox="" srcDoc={html} title={name} referrerPolicy="no-referrer" />}
    </>
  )
}

/**
 * The page with its scripts running. This page's own policy allows no inline script and a srcDoc frame would inherit it,
 * so the frame is the server's empty /preview-frame (api.py, PREVIEW_HEADERS: its own origin, no network), which writes
 * what it is sent once. '*': an opaque origin has no name to send to, and only that frame gets the message.
 */
function RunningPage({ html, name }: { html: string; name: string }) {
  const sent = useRef(false)
  return (
    <iframe className="html-frame" src="/preview-frame" sandbox="allow-scripts allow-forms" title={name} referrerPolicy="no-referrer"
      onLoad={(e) => {
        if (sent.current) return
        sent.current = true
        e.currentTarget.contentWindow?.postMessage(html, '*')
      }} />
  )
}
