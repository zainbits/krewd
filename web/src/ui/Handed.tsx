/**
 * Files an agent handed back, shown as they are where its reply names them (rules: lib/handed; the app's
 * HandedPreviews.kt): a picture of a video, PDF or page, a text's first words, a sound with its wave, an app with its
 * name. A press opens the viewer; a video and a sound play in place, never by themselves. What a preview needs is asked
 * for when it comes near the screen.
 */
import { useEffect, useRef, useState, type ReactNode } from 'react'
import { DeviceMobile, DownloadSimple, File, FileArchive, FileHtml, FilePdf, FileText, FilmSlate, Image, MusicNote, Pause, Play, Table, type Icon } from '@phosphor-icons/react'
import { fileKind, type FileKind } from '../lib/chatFiles'
import { arrange, clock, fileQuote, fileWords, lookOf, type FileAbout, type Look } from '../lib/handed'
import type { FileRef } from '../lib/models'
import { store } from '../lib/store'
import { IconButton } from './kit'
import { openLightbox } from './Lightbox'
import { Markdown } from './Markdown'
import { navigate } from './nav'
import { HandedImages, NoteHere } from './Pictures'
import { openPreview } from './Preview'

const ICONS: Record<FileKind, Icon> = {
  picture: Image, video: FilmSlate, sound: MusicNote, app: DeviceMobile, pdf: FilePdf, page: FileHtml, table: Table, archive: FileArchive, text: FileText, other: File,
}
export const KindIcon = ({ name }: { name: string }) => { const I = ICONS[fileKind(name)]; return <I weight="duotone" /> }

export const fileUrl = (f: { path: string }) => `/api/files?path=${encodeURIComponent(f.path)}`

/** A press on a file, or on a mention of it: pictures in the viewer, the rest in the preview, or a download. */
export function openFile(f: FileRef) {
  if (lookOf(f) === 'picture') openLightbox([{ name: f.name, load: () => store.blobUrl(fileUrl(f)) }], 0)
  else void openPreview(f, fileUrl(f))
}

/** Small pictures fetched since this page was loaded, the newest 300 (an address given back leaves shown pictures as they are). */
const small = new Map<string, Promise<string>>()
function smallCopy(file: { path: string; version: string }, width: number): Promise<string> {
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

/** Runs [near] once, when the box first comes near the screen; again when [key] changes. */
function useNear(key: string, near: () => void) {
  const box = useRef<HTMLSpanElement>(null)
  useEffect(() => {
    const el = box.current
    if (!el) return
    const watch = new IntersectionObserver((seen) => {
      if (!seen.some((s) => s.isIntersecting)) return
      watch.disconnect()
      near()
    }, { rootMargin: '400px' })
    watch.observe(el)
    return () => watch.disconnect()
  }, [key]) // eslint-disable-line react-hooks/exhaustive-deps
  return box
}

/** The file's small picture, asked for once it comes near the screen; [other] where there is none. */
export function SmallPicture({ file, width, other }: { file: { path: string; version: string }; width: number; other: ReactNode }) {
  const [url, setUrl] = useState<string | null>(null)
  const [failed, setFailed] = useState(false)
  const now = useRef('')
  const key = `${file.path} ${file.version} ${width}`
  now.current = key
  const box = useNear(key, () => {
    setFailed(false)
    smallCopy(file, width).then((u) => now.current === key && setUrl(u), () => now.current === key && setFailed(true))
  })
  return <span ref={box} className="small-picture">{url ? <img src={url} alt="" /> : failed ? other : null}</span>
}

/** What is known of the files shown lately; asked for again after a minute, since a file can change. */
const abouts = new Map<string, { at: number; got: Promise<FileAbout> }>()
const ABOUT_MS = 60_000
function aboutOf(path: string): Promise<FileAbout> {
  const kept = abouts.get(path)
  if (kept && Date.now() - kept.at < ABOUT_MS) return kept.got
  // The first look at a long sound or a page takes the server a few seconds.
  const got = store.api.call<FileAbout>('GET', `/api/files/about?path=${encodeURIComponent(path)}`, { timeoutMs: 45_000 })
  got.catch(() => abouts.delete(path))
  abouts.set(path, { at: Date.now(), got })
  if (abouts.size > 300) abouts.delete(abouts.keys().next().value!)
  return got
}
function useAbout(f: FileRef) {
  const [about, setAbout] = useState<FileAbout | null>(null)
  const [gone, setGone] = useState(false)
  const box = useNear(f.path, () => { aboutOf(f.path).then(setAbout, () => setGone(true)) })
  return { about, gone, box }
}

/** One thing plays at a time. */
let playing: HTMLMediaElement | null = null
function onlyThis(el: HTMLMediaElement) {
  if (playing && playing !== el) playing.pause()
  playing = el
}

/** An address the browser's own player can use (it cannot send the token): asked for on the first press. */
export function usePlayUrl(path: string) {
  const [url, setUrl] = useState<string | null>(null)
  const ask = async () => {
    try {
      setUrl((await store.api.call<{ url: string }>('POST', '/api/files/play', { body: { path }, cookies: true })).url)
      return true
    } catch (e) {
      store.toast(`Cannot play it: ${(e as Error).message}`)
      return false
    }
  }
  return { url, ask }
}

export function VideoPlayer({ url, name, onFailed }: { url: string; name: string; onFailed?: () => void }) {
  return (
    <video className="fp-video" src={url} controls autoPlay playsInline aria-label={name} onPlay={(e) => onlyThis(e.currentTarget)}
      onError={() => { store.toast(`This browser cannot play ${name}. Download it instead.`); onFailed?.() }} />
  )
}

/** What a card shows of the file, before a press. */
function Face({ file, look, about, large }: { file: FileRef; look: Look; about: FileAbout | null; large: boolean }) {
  const icon = <KindIcon name={file.name} />
  if (look === 'text') {
    if (!about) return null
    if (!about.peek) return <span className="fp-none">{icon}</span>
    return /\.(md|markdown)$/i.test(file.name)
      ? <div className="fp-words" inert><Markdown text={about.peek} live /></div>
      : <pre className="fp-words code" inert>{about.peek}</pre>
  }
  return about && <SmallPicture file={{ path: file.path, version: about.version }} width={large ? 1200 : 640} other={<span className="fp-none">{icon}</span>} />
}

function FileCard({ file, id, size }: { file: FileRef; id: number; size: 'single' | 'large' | 'tile' }) {
  const look = lookOf(file)
  const { about, gone, box } = useAbout(file)
  const { url, ask } = usePlayUrl(file.path)
  const [plays, setPlays] = useState(false)
  const video = look === 'video'
  const press = async () => { if (!video) openFile(file); else if (await ask()) setPlays(true) }
  return (
    <span ref={box} className={`artifact fp-card s-${size} k-${look}`} data-part={`f${id}`} data-quote={fileQuote(file)} title={file.path}>
      <span className="fp-face">
        {plays && url ? <VideoPlayer url={url} name={file.name} onFailed={() => setPlays(false)} /> : (
          <>
            {gone ? <span className="fp-none"><KindIcon name={file.name} /></span> : <Face file={file} look={look} about={about} large={size !== 'tile'} />}
            {video && <span className="fp-play"><Play weight="fill" /></span>}
            {video && !!about?.seconds && <span className="fp-time">{clock(about.seconds)}</span>}
            <button type="button" className="fp-open" aria-label={`${video ? 'Play' : 'Open'} ${file.name}`} onClick={() => void press()} />
          </>
        )}
        <NoteHere what={look === 'picture' ? 'picture' : 'file'} />
      </span>
      <span className="fp-foot">
        <span className="grow min0 col">
          <span className="title-s ellipsis">{file.name}</span>
          {size !== 'tile' && <span className="small muted ellipsis">{gone ? 'Not there any more' : fileWords(file, about)}</span>}
        </span>
        {size !== 'tile' && <IconButton size="s" label={`Download ${file.name}`} onClick={() => void store.download(fileUrl(file), file.name)}><DownloadSimple /></IconButton>}
      </span>
    </span>
  )
}

function FileLine({ file, id }: { file: FileRef; id: number }) {
  const look = lookOf(file)
  const { about, gone, box } = useAbout(file)
  const words = (
    <span className="grow min0 col">
      <span className="title-s ellipsis">{look === 'app' && about?.label ? [about.label, about.app_version].filter(Boolean).join(' ') : file.name}</span>
      <span className="small muted ellipsis">{gone ? 'Not there any more' : fileWords(file, about)}</span>
    </span>
  )
  return (
    <span ref={box} className={`artifact fp-row k-${look}`} data-part={`f${id}`} data-quote={fileQuote(file)} title={file.path}>
      {look === 'sound' ? <Sound file={file} about={about} words={words} /> : (
        <>
          <span className="fp-mark"><KindIcon name={file.name} /></span>
          {openPreview.can(file) ? <button type="button" className="fp-name" aria-label={`Open ${file.name}`} onClick={() => openFile(file)}>{words}</button> : words}
        </>
      )}
      <NoteHere what="file" />
      <IconButton size="s" label={`Download ${file.name}`} onClick={() => void store.download(fileUrl(file), file.name)}><DownloadSimple /></IconButton>
    </span>
  )
}

/** A sound: its wave fills as it plays, and a press on the wave goes there. */
function Sound({ file, about, words }: { file: FileRef; about: FileAbout | null; words: ReactNode }) {
  const audio = useRef<HTMLAudioElement>(null)
  const { url, ask } = usePlayUrl(file.path)
  const [on, setOn] = useState(false)
  const [at, setAt] = useState(0)
  const [length, setLength] = useState(0)
  const total = about?.seconds || length
  const toggle = async () => {
    const el = audio.current
    if (!el || !url) return void ask()
    if (el.paused) void el.play().catch(() => {})
    else el.pause()
  }
  const bars = about?.bars?.length ? about.bars : Array<number>(56).fill(18)
  const seek = (to: number) => { if (audio.current && total) { audio.current.currentTime = Math.min(total, Math.max(0, to)); setAt(audio.current.currentTime) } }
  return (
    <>
      <button type="button" className="fp-mark play" aria-label={`${on ? 'Pause' : 'Play'} ${file.name}`} onClick={() => void toggle()}>{on ? <Pause weight="fill" /> : <Play weight="fill" />}</button>
      <span className="grow min0 col">
        {words}
        <span className="fp-wave" role="slider" tabIndex={url ? 0 : -1} aria-label="Position" aria-valuemin={0} aria-valuemax={Math.round(total)} aria-valuenow={Math.round(at)} aria-valuetext={clock(at)}
          onClick={(e) => { const r = e.currentTarget.getBoundingClientRect(); seek(((e.clientX - r.left) / r.width) * total) }}
          onKeyDown={(e) => { const by = { ArrowLeft: -5, ArrowRight: 5 }[e.key]; if (by) { e.preventDefault(); seek(at + by) } }}>
          {bars.map((b, i) => <i key={i} className={total && (i + 0.5) / bars.length <= at / total ? 'done' : ''} style={{ height: `${Math.max(8, b)}%` }} />)}
        </span>
      </span>
      {(on || at > 0) && <span className="small muted fp-at">{clock(at)}</span>}
      {url && <audio ref={audio} src={url} autoPlay onPlay={(e) => { onlyThis(e.currentTarget); setOn(true) }} onPause={() => setOn(false)} onEnded={() => setAt(0)}
        onTimeUpdate={(e) => setAt(e.currentTarget.currentTime)} onLoadedMetadata={(e) => Number.isFinite(e.currentTarget.duration) && setLength(e.currentTarget.duration)}
        onError={() => store.toast(`This browser cannot play ${file.name}. Download it instead.`)} />}
    </>
  )
}

/** The previews of the files a reply names in one place; [ids] are their numbers in the row, for margin notes. */
export function HandedGroup({ files, ids }: { files: FileRef[]; ids: number[] }) {
  const looks = files.map(lookOf)
  if (looks.every((l) => l === 'picture')) return <HandedImages files={files} ids={ids} />
  const { rows, rowsFirst, large, tiles, more } = arrange(looks)
  const lines = rows.length > 0 && <div className="fp-rows">{rows.map((i) => <FileLine key={files[i].path} file={files[i]} id={ids[i]} />)}</div>
  const all = () => navigate(`/chat/${store.state.chat?.id}/files`)
  const inTiles = more > 0 && tiles.length % 2 === 1
  return (
    <div className="fp-group">
      {rowsFirst && lines}
      {large !== null && <FileCard file={files[large]} id={ids[large]} size={tiles.length ? 'large' : 'single'} />}
      {tiles.length > 0 && (
        <div className="fp-tiles">
          {tiles.map((i) => <FileCard key={files[i].path} file={files[i]} id={ids[i]} size="tile" />)}
          {inTiles && <button type="button" className="fp-more" onClick={all}><b>+{more}</b><span className="small">Show all files</span></button>}
        </div>
      )}
      {!rowsFirst && lines}
      {more > 0 && !inTiles && <button type="button" className="fp-more line" onClick={all}><b>+{more}</b> Show all files</button>}
    </div>
  )
}

/** Files of a turn that no reply names outside a code block: pictures as they are, the rest as rows. */
export function HandedRest({ itemKey, files }: { itemKey: string; files: FileRef[] }) {
  const pictures = files.filter((f) => lookOf(f) === 'picture')
  return (
    <div className="handed-files" data-item={itemKey}>
      {pictures.length > 0 && <HandedImages files={pictures} ids={pictures.map((f) => files.indexOf(f))} />}
      {files.length > pictures.length && <div className="fp-rows">{files.map((f, i) => (pictures.includes(f) ? null : <FileLine key={f.path} file={f} id={i} />))}</div>}
    </div>
  )
}
