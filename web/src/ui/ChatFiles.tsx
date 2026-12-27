/**
 * All the files of a chat on one page (`/chat/<id>/files`, opened from This chat; the app's ChatFilesScreen.kt): what its
 * replies handed back and what its agent made in the shared folders without saying so. As a grid (masonry: each picture
 * in its own shape) or a list, the owner's pick for all their devices. A click does what it does in the chat: pictures
 * open in the viewer, through all of them, Markdown and the like in the preview, anything else downloads.
 */
import { useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react'
import { ArrowLeft, DeviceMobile, DownloadSimple, File, FileArchive, FileHtml, FilePdf, FileText, FilmSlate, Image, MusicNote, Table, type Icon } from '@phosphor-icons/react'
import { countWords, fileKind, masonry, tileShape, typeName, type ChatFile, type ChatFileList, type FileKind } from '../lib/chatFiles'
import { bytes } from '../lib/format'
import { messageTime } from '../lib/message'
import { isBusy } from '../lib/models'
import { store, useStore } from '../lib/store'
import { Button, IconButton, Segments } from './kit'
import { openLightbox } from './Lightbox'
import { openPreview } from './Preview'
import { goBack } from './nav'

/** The lists of the last chats looked at, so a page opens with what it showed before. */
const kept = new Map<string, ChatFileList>()
const listeners = new Set<() => void>()
const keep = (id: string, list: ChatFileList) => {
  kept.delete(id)
  kept.set(id, list)
  if (kept.size > 20) kept.delete(kept.keys().next().value!)
  listeners.forEach((f) => f())
}

/** While the agent works, the list is asked for again after its steps, at most this often. */
const WORKING_MS = 8000

export function useChatFiles(id: string) {
  const list = useSyncExternalStore((f) => { listeners.add(f); return () => listeners.delete(f) }, () => kept.get(id) ?? null)
  const busy = useStore((s) => { const x = s.sessions.find((y) => y.id === id); return !!x && isBusy(x) })
  const steps = useStore((s) => s.live[id]?.steps ?? 0)
  const online = useStore((s) => s.connection.kind === 'online')
  const [error, setError] = useState<string | null>(null)
  const [tries, setTries] = useState(0)
  const last = useRef({ at: 0, busy, tries })
  useEffect(() => {
    if (!online) return
    let live = true
    const load = () => {
      last.current = { at: Date.now(), busy, tries }
      // The first look at a long chat goes through its whole history.
      store.api.call<ChatFileList>('GET', `/api/sessions/${id}/files`, { timeoutMs: 60_000 })
        .then((r) => { keep(id, r); if (live) setError(null) }, (e) => live && setError((e as Error).message))
    }
    const same = last.current.busy === busy && last.current.tries === tries
    const wait = same ? Math.max(0, last.current.at + WORKING_MS - Date.now()) : 0
    const t = setTimeout(load, wait)
    return () => { live = false; clearTimeout(t) }
  }, [id, busy, steps, online, tries])
  return { list, error, online, retry: () => setTries((n) => n + 1) }
}

const urlOf = (f: ChatFile) => `/api/files?path=${encodeURIComponent(f.path)}`
const ICONS: Record<FileKind, Icon> = {
  picture: Image, video: FilmSlate, sound: MusicNote, app: DeviceMobile, pdf: FilePdf, page: FileHtml, table: Table, archive: FileArchive, text: FileText, other: File,
}
const KindIcon = ({ name }: { name: string }) => { const I = ICONS[fileKind(name)]; return <I weight="duotone" /> }

export function ChatFiles({ id }: { id: string }) {
  const title = useStore((s) => s.sessions.find((x) => x.id === id)?.title)
  const view = useStore((s) => (s.prefs.files_view === 'list' ? 'list' : 'grid'))
  const { list, error, online, retry } = useChatFiles(id)
  const files = list?.files ?? []
  const open = (f: ChatFile) => {
    if (fileKind(f.name) !== 'picture') return void openPreview(f, urlOf(f))
    const pictures = files.filter((x) => fileKind(x.name) === 'picture')
    openLightbox(pictures.map((x) => ({ name: x.name, load: () => store.blobUrl(urlOf(x)) })), pictures.indexOf(f))
  }
  return (
    <div className="page">
      <div className="page-inner wide files-page">
        <div className="files-head">
          <IconButton label="Back to the chat" onClick={() => goBack(`/chat/${id}`)}><ArrowLeft /></IconButton>
          <div className="grow min0">
            <h1>Files</h1>
            <div className="small muted ellipsis">{[list && countWords(files.length, list.total), title].filter(Boolean).join(' · ')}</div>
          </div>
          <Segments label="Show as" options={[{ id: 'grid', label: 'Grid' }, { id: 'list', label: 'List' }]} value={view} onChange={(v) => void store.setPref('files_view', v)} />
        </div>
        {error && <div className="notice error">Could not load the files: {error} <Button variant="text" onClick={retry}>Try again</Button></div>}
        {!list && !error && <div className="muted center-note">{online ? 'Looking for the files…' : 'Waiting for the connection…'}</div>}
        {list && files.length === 0 && (
          <div className="center-empty files-none">
            <p className="title-s">No files yet</p>
            <p className="muted">What this chat’s agent saves in the shared folder shows here, also when its reply does not say so.</p>
          </div>
        )}
        {files.length > 0 && (view === 'grid' ? <Grid files={files} onOpen={open} /> : <List files={files} onOpen={open} />)}
      </div>
    </div>
  )
}

/** Small copies fetched since this page was loaded, the newest 300 (an address given back leaves shown pictures as they are). */
const small = new Map<string, Promise<string>>()
function smallCopy(file: ChatFile, width: number): Promise<string> {
  const path = `/api/files/thumb?path=${encodeURIComponent(file.path)}&w=${width}&v=${file.version}`
  let got = small.get(path)
  if (!got) {
    got = store.blobUrl(path)
    got.catch(() => small.delete(path))
  }
  small.delete(path)
  small.set(path, got)
  if (small.size > 300) {
    const [oldest, url] = small.entries().next().value!
    small.delete(oldest)
    url.then(URL.revokeObjectURL, () => {})
  }
  return got
}

/** The picture's small copy, asked for once it comes near the screen; [other] until then and where there is none. */
function SmallPicture({ file, width, other }: { file: ChatFile; width: number; other: ReactNode }) {
  const box = useRef<HTMLSpanElement>(null)
  const [url, setUrl] = useState<string | null>(null)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    const el = box.current
    if (!el) return
    let live = true
    setFailed(false)
    const near = new IntersectionObserver((seen) => {
      if (!seen.some((s) => s.isIntersecting)) return
      near.disconnect()
      smallCopy(file, width).then((u) => live && setUrl(u), () => live && setFailed(true))
    }, { rootMargin: '400px' })
    near.observe(el)
    return () => { live = false; near.disconnect() }
  }, [file.path, file.version, width]) // eslint-disable-line react-hooks/exhaustive-deps
  return <span ref={box} className="small-picture">{url ? <img src={url} alt="" /> : failed ? other : null}</span>
}

const GAP = 12
const COLUMN = 220

function Grid({ files, onOpen }: { files: ChatFile[]; onOpen: (f: ChatFile) => void }) {
  const box = useRef<HTMLDivElement>(null)
  const [width, setWidth] = useState(0)
  useLayoutEffect(() => {
    const el = box.current!
    const fit = () => setWidth(el.clientWidth)
    fit()
    const watch = new ResizeObserver(fit)
    watch.observe(el)
    return () => watch.disconnect()
  }, [])
  const columns = Math.max(2, Math.floor((width + GAP) / (COLUMN + GAP)))
  const tile = Math.max(1, (width - GAP * (columns - 1)) / columns)
  // About how tall each tile is, in tile widths: its picture or words, and the lines with its name.
  const heights = files.map((f) => (GAP + 52) / tile + (fileKind(f.name) === 'picture' ? tileShape(f) : (64 + 17 * Math.min(6, Math.ceil((f.peek?.length ?? 0) / 28))) / tile))
  return (
    <div className="files-grid" ref={box}>
      {width > 0 && masonry(heights, columns).map((column, c) => (
        <div key={c} className="files-column">
          {column.map((i) => <GridTile key={files[i].path} file={files[i]} onOpen={onOpen} />)}
        </div>
      ))}
    </div>
  )
}

function GridTile({ file: f, onOpen }: { file: ChatFile; onOpen: (f: ChatFile) => void }) {
  const picture = fileKind(f.name) === 'picture'
  return (
    <button type="button" className="file-tile" title={f.path} onClick={() => onOpen(f)}>
      {picture
        ? <span className="file-picture" style={{ aspectRatio: 1 / tileShape(f) }}><SmallPicture file={f} width={480} other={<KindIcon name={f.name} />} /></span>
        : <span className="file-face"><KindIcon name={f.name} />{f.peek && <span className="file-peek">{f.peek}</span>}</span>}
      <span className="file-words">
        <span className="title-s file-name">{f.name}</span>
        <span className="small muted ellipsis">{typeName(f.name)} · {bytes(f.size)}</span>
      </span>
    </button>
  )
}

function List({ files, onOpen }: { files: ChatFile[]; onOpen: (f: ChatFile) => void }) {
  return (
    <div className="files-list">
      {files.map((f) => (
        <div key={f.path} className="file-row">
          <button type="button" className="file-open" title={f.path} onClick={() => onOpen(f)}>
            <span className="file-mark">{fileKind(f.name) === 'picture' ? <SmallPicture file={f} width={160} other={<KindIcon name={f.name} />} /> : <KindIcon name={f.name} />}</span>
            <span className="grow min0 col">
              <span className="title-s file-name">{f.name}</span>
              <span className="small muted">{[typeName(f.name), bytes(f.size), messageTime(f.at), f.folder, !f.named && 'not\u00a0in\u00a0a\u00a0reply'].filter(Boolean).join(' · ')}</span>
            </span>
          </button>
          <IconButton label={`Download ${f.name}`} onClick={() => void store.download(urlOf(f), f.name)}><DownloadSimple /></IconButton>
        </div>
      ))}
    </div>
  )
}
