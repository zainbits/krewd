/** Pictures full size (sent pictures, tool screenshots, diagrams): arrows or the keys move between them, Esc closes. */
import { useEffect, useState, useSyncExternalStore } from 'react'
import { CaretLeft, CaretRight, DownloadSimple, X } from '@phosphor-icons/react'
import { IconButton } from './kit'

/** [themed]: drawn in the theme's colours on a clear ground (a diagram), so it is shown on the theme's own. */
export interface Picture { src: string; name: string; themed?: boolean }
let shown: { list: Picture[]; at: number } | null = null
const listeners = new Set<() => void>()
const emit = () => listeners.forEach((f) => f())

export function openLightbox(list: Picture[], at: number) {
  shown = { list, at }
  emit()
}

export function Lightbox() {
  const state = useSyncExternalStore((f) => { listeners.add(f); return () => listeners.delete(f) }, () => shown)
  const [zoom, setZoom] = useState(false)
  useEffect(() => {
    if (!state) return
    const key = (e: KeyboardEvent) => {
      if (e.key === 'Escape') { shown = null; emit() }
      if (e.key === 'ArrowLeft' && state.at > 0) { shown = { ...state, at: state.at - 1 }; emit() }
      if (e.key === 'ArrowRight' && state.at < state.list.length - 1) { shown = { ...state, at: state.at + 1 }; emit() }
    }
    window.addEventListener('keydown', key)
    return () => window.removeEventListener('keydown', key)
  }, [state])
  if (!state) return null
  const pic = state.list[state.at]
  const close = () => { shown = null; setZoom(false); emit() }
  return (
    <div className={`lightbox${pic.themed ? ' themed' : ''}`} role="dialog" aria-label="Picture" onClick={close}>
      <div className="lightbox-bar" onClick={(e) => e.stopPropagation()}>
        <span className="grow">{pic.name}{state.list.length > 1 ? ` · ${state.at + 1} of ${state.list.length}` : ''}</span>
        <a className="icon-btn" href={pic.src} download={pic.name} title="Save"><DownloadSimple /></a>
        <IconButton onClick={close} label="Close (Esc)"><X /></IconButton>
      </div>
      {state.at > 0 && <button className="lightbox-nav left" onClick={(e) => { e.stopPropagation(); shown = { ...state, at: state.at - 1 }; emit() }}><CaretLeft /></button>}
      <img className={zoom ? 'zoomed' : ''} src={pic.src} alt={pic.name} onClick={(e) => { e.stopPropagation(); setZoom(!zoom) }} />
      {state.at < state.list.length - 1 && <button className="lightbox-nav right" onClick={(e) => { e.stopPropagation(); shown = { ...state, at: state.at + 1 }; emit() }}><CaretRight /></button>}
    </div>
  )
}
