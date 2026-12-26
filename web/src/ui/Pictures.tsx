/** Pictures in a chat: thumbnails that open full size, and the ones an agent handed back, which take margin notes. */
import { useEffect, useState } from 'react'
import { File as FileIcon, NotePencil } from '@phosphor-icons/react'
import type { FileRef } from '../lib/models'
import { fileQuote } from '../lib/pictures'
import { store } from '../lib/store'
import { Chip } from './kit'
import { openLightbox } from './Lightbox'

export function useBlob(path: string | null) {
  const [url, setUrl] = useState<string | null>(null)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    if (!path) return
    let live = true
    let made: string | null = null
    store.blobUrl(path).then((u) => { made = u; if (live) setUrl(u); else URL.revokeObjectURL(u) }, () => live && setFailed(true))
    return () => { live = false; if (made) URL.revokeObjectURL(made) }
  }, [path])
  return { url, failed }
}

export function Thumb({ path, name, all, at, className }: { path: string; name: string; all: { path: string; name: string }[]; at: number; className?: string }) {
  const { url, failed } = useBlob(path)
  const open = async () => {
    const list = await Promise.all(all.map(async (x) => ({ src: await store.blobUrl(x.path), name: x.name })))
    openLightbox(list, at)
  }
  if (failed) return <Chip icon={<FileIcon />}>{name}</Chip>
  // The picture whole, at its own aspect ratio, scaled down to fit the box the class sets (never cropped).
  return <button className={`thumb${url ? '' : ' loading'}${className ? ` ${className}` : ''}`} onClick={open} title={name}>{url ? <img src={url} alt={name} /> : <span className="spinner" />}</button>
}

/** Notes the picture or file it is in (Notes.tsx, NoteLayer hears the click): on a picture it shows under the pointer,
 *  and always where there is none. */
export function NoteHere({ what }: { what: 'picture' | 'file' }) {
  return <button type="button" className="note-here" aria-label={`Note this ${what}`} title={`Note this ${what} (it goes with your next message)`}><NotePencil weight="bold" /></button>
}

/** Pictures the agent handed back, shown as they are (the app's HandedImages): whole, at their own aspect ratio, as
 *  large as the column allows up to a height limit; a click opens them full size. Each takes a margin note as part
 *  `f<id>` of the row around it. */
export function HandedImages({ files, ids }: { files: FileRef[]; ids: number[] }) {
  const all = files.map((f) => ({ path: `/api/files?path=${encodeURIComponent(f.path)}`, name: f.name }))
  return (
    <div className={`thumbs handed-pics${all.length > 1 ? ' several' : ''}`}>
      {files.map((f, i) => (
        <span key={f.path} className="artifact" data-part={`f${ids[i]}`} data-quote={fileQuote(f)}>
          <Thumb path={all[i].path} name={f.name} all={all} at={i} className="handed-pic" />
          <NoteHere what="picture" />
        </span>
      ))}
    </div>
  )
}
