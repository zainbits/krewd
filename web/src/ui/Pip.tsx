/**
 * The browser picture-in-picture over a chat (the app's Pip.kt): the tab the chat's agent uses, from the session's
 * `browser_view` (live with a red dot while the turn uses it, paused after; it folds after a minute of agent work
 * without the browser; a close lasts for the turn, `store.pipHidden`). Drag it to any corner; drag its
 * inner corner to resize (the width is kept per shape in this browser); a click opens the tab in the Browser page.
 */
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { X } from '@phosphor-icons/react'
import { store, useStore } from '../lib/store'
import { CONNECTING, useTabStream } from './BrowserPage'
import { navigate } from './nav'

const MARGIN = 16
const SIZE_KEY = 'krewd.pip'
const MIN = { wide: 200, tall: 120 }

interface Saved { wide: number; tall: number; x: 0 | 1; y: 0 | 1 }

function readSaved(): Saved {
  try {
    const s = JSON.parse(localStorage.getItem(SIZE_KEY) ?? '{}')
    return { wide: Number(s.wide) || 340, tall: Number(s.tall) || 170, x: s.x === 0 ? 0 : 1, y: s.y === 1 ? 1 : 0 }
  } catch {
    return { wide: 340, tall: 170, x: 1, y: 0 }
  }
}

export function BrowserPip({ chatId, tabId, label, live, top, bottom }: { chatId: string; tabId: string; label: string; live: boolean; top: number; bottom: number }) {
  const high = useStore((s) => !!s.prefs.browser_high_quality)
  const canvas = useRef<HTMLCanvasElement>(null)
  const self = useRef<HTMLDivElement>(null)
  const [saved, setSaved] = useState(readSaved)
  const [ratio, setRatio] = useState(16 / 9)
  const [area, setArea] = useState({ w: 0, h: 0 })
  const [drag, setDrag] = useState<{ x: number; y: number } | null>(null)
  const [width, setWidth] = useState<number | null>(null)  // while resizing
  const status = useTabStream(tabId, canvas, high, () => store.pipGone(tabId))  // no full-size frames: it is small
  // Connecting (no picture yet), Reconnecting (a few failed tries), then why it stays down.
  const connecting = status === CONNECTING

  useEffect(() => { localStorage.setItem(SIZE_KEY, JSON.stringify(saved)) }, [saved])
  // The tab's shape comes with its frames (a phone-layout tab is tall).
  useEffect(() => {
    const c = canvas.current
    if (!c) return
    const watch = new ResizeObserver(() => { if (c.width && c.height) setRatio(c.width / c.height) })
    watch.observe(c)
    return () => watch.disconnect()
  }, [])
  useLayoutEffect(() => {
    const parent = self.current?.parentElement
    if (!parent) return
    const watch = new ResizeObserver(() => setArea({ w: parent.clientWidth, h: parent.clientHeight }))
    watch.observe(parent)
    return () => watch.disconnect()
  }, [])

  const wide = ratio >= 1
  const roomW = Math.max(0, area.w - MARGIN * 2)
  const roomH = Math.max(0, area.h - top - bottom - MARGIN * 2)
  // The side the size follows (width when wide, height when tall), so the tab keeps its shape and fits the chat.
  const maxSide = Math.max(wide ? MIN.wide : MIN.tall, wide ? Math.min(roomW * 0.6, roomH * ratio) : Math.min(roomH, roomW * 0.4 / ratio))
  const side = Math.min(Math.max(width ?? (wide ? saved.wide : saved.tall), wide ? MIN.wide : MIN.tall), maxSide)
  const w = wide ? side : side * ratio
  const h = wide ? side / ratio : side
  const maxX = Math.max(0, roomW - w)
  const maxY = Math.max(0, roomH - h)
  const x = drag?.x ?? saved.x * maxX
  const y = drag?.y ?? saved.y * maxY

  // Moving: a press that moves more than a few pixels drags (and snaps to the nearest corner); one that does not opens.
  const press = (e: React.PointerEvent) => {
    if ((e.target as Element).closest('button, .pip-resize') || e.button !== 0) return
    const el = e.currentTarget as HTMLElement
    el.setPointerCapture(e.pointerId)
    const from = { px: e.clientX, py: e.clientY, x, y }
    let moved = false
    let at = { x, y }
    const move = (m: PointerEvent) => {
      const dx = m.clientX - from.px
      const dy = m.clientY - from.py
      if (!moved && Math.hypot(dx, dy) < 5) return
      moved = true
      at = { x: Math.min(Math.max(0, from.x + dx), maxX), y: Math.min(Math.max(0, from.y + dy), maxY) }
      setDrag(at)
    }
    const up = () => {
      el.removeEventListener('pointermove', move)
      el.removeEventListener('pointerup', up)
      el.removeEventListener('pointercancel', up)
      if (!moved) return navigate(`/browser/${tabId}`)
      setSaved((s) => ({ ...s, x: at.x > maxX / 2 ? 1 : 0, y: at.y > maxY / 2 ? 1 : 0 }))
      setDrag(null)
    }
    el.addEventListener('pointermove', move)
    el.addEventListener('pointerup', up)
    el.addEventListener('pointercancel', up)
  }

  // Resizing from the corner that faces the chat: it grows away from the corner the PiP sits in.
  const resize = (e: React.PointerEvent) => {
    e.stopPropagation()
    const el = e.currentTarget as HTMLElement
    el.setPointerCapture(e.pointerId)
    const from = { px: e.clientX, py: e.clientY, side }
    let now = side
    const move = (m: PointerEvent) => {
      const dx = (m.clientX - from.px) * (saved.x === 1 ? -1 : 1)
      const dy = (m.clientY - from.py) * (saved.y === 1 ? -1 : 1)
      // Follow whichever way the pointer went further, in the units of the side being sized.
      const grow = wide ? Math.max(dx, dy * ratio) : Math.max(dy, dx / ratio)
      now = Math.min(Math.max(from.side + grow, wide ? MIN.wide : MIN.tall), maxSide)
      setWidth(now)
    }
    const up = () => {
      el.removeEventListener('pointermove', move)
      el.removeEventListener('pointerup', up)
      el.removeEventListener('pointercancel', up)
      setSaved((s) => (wide ? { ...s, wide: Math.round(now) } : { ...s, tall: Math.round(now) }))
      setWidth(null)
    }
    el.addEventListener('pointermove', move)
    el.addEventListener('pointerup', up)
    el.addEventListener('pointercancel', up)
  }

  return (
    <div ref={self} className={`pip${drag ? ' dragging' : ''}${width !== null ? ' sizing' : ''}`}
      style={{ left: MARGIN + x, top: top + MARGIN + y, width: w, height: h, visibility: area.w ? 'visible' : 'hidden' }}
      onPointerDown={press} title="Open the tab" role="link" tabIndex={0}
      onKeyDown={(e) => { if (e.key === 'Enter') navigate(`/browser/${tabId}`) }}>
      <canvas ref={canvas} width={1600} height={900} className={status && !connecting ? 'dim' : undefined} />
      {connecting && <div className="pip-status"><span className="spinner" /></div>}
      <div className="pip-label">
        {(status || live) && <span className={`dot${status ? ' off' : ''}`} />}
        <span className="ellipsis">{connecting ? 'Connecting…' : status ?? label}</span>
      </div>
      <button className="pip-close" title="Hide the live view" aria-label="Hide the live view" onClick={() => store.hidePip(chatId, tabId)}><X weight="bold" /></button>
      <div className={`pip-resize ${saved.x ? 'l' : 'r'}${saved.y ? 't' : 'b'}`} onPointerDown={resize} title="Drag to resize" />
    </div>
  )
}
