/** Pictures full size (sent pictures, tool screenshots, diagrams): arrows, the keys or a swipe move between them, Esc closes. */
import { useEffect, useRef, useState, useSyncExternalStore } from 'react'
import { CaretLeft, CaretRight, DownloadSimple, X } from '@phosphor-icons/react'
import { IconButton } from './kit'
import { IOS } from '../lib/device'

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
  const from = useRef<{ x: number; y: number } | null>(null)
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
  const step = (by: number) => { const at = state.at + by; if (at >= 0 && at < state.list.length) { shown = { ...state, at }; setZoom(false); emit() } }
  const close = () => { shown = null; setZoom(false); emit() }
  return (
    <div className={`lightbox${pic.themed ? ' themed' : ''}${zoom ? ' zoom' : ''}`} role="dialog" aria-label="Picture" onClick={close}
      onTouchStart={(e) => { from.current = !zoom && e.touches.length === 1 && (window.visualViewport?.scale ?? 1) < 1.05 ? { x: e.touches[0].clientX, y: e.touches[0].clientY } : null }}
      onTouchEnd={(e) => {
        const dx = e.changedTouches[0].clientX - (from.current?.x ?? 0), dy = e.changedTouches[0].clientY - (from.current?.y ?? 0)
        if (from.current && Math.abs(dx) > 60 && Math.abs(dx) > Math.abs(dy) * 1.5) step(dx < 0 ? 1 : -1)
        from.current = null
      }}>
      <div className="lightbox-bar" onClick={(e) => e.stopPropagation()}>
        <span className="grow">{pic.name}{state.list.length > 1 ? ` · ${state.at + 1} of ${state.list.length}` : ''}</span>
        {IOS ? <span className="small">Hold the picture to save it</span> : <a className="icon-btn" href={pic.src} download={pic.name} title="Save"><DownloadSimple /></a>}
        <IconButton onClick={close} label="Close (Esc)"><X /></IconButton>
      </div>
      {state.at > 0 && <button className="lightbox-nav left" onClick={(e) => { e.stopPropagation(); shown = { ...state, at: state.at - 1 }; emit() }}><CaretLeft /></button>}
      <img className={zoom ? 'zoomed' : ''} src={pic.src} alt={pic.name} onClick={(e) => { e.stopPropagation(); setZoom(!zoom) }} />
      {state.at < state.list.length - 1 && <button className="lightbox-nav right" onClick={(e) => { e.stopPropagation(); shown = { ...state, at: state.at + 1 }; emit() }}><CaretRight /></button>}
    </div>
  )
}
