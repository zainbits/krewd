/**
 * The browser picture-in-picture over a chat (the app's Pip.kt): the tab the chat's agent uses, from the session's
 * `browser_view` (live with a red dot while the turn uses it, paused after; it goes after a minute of agent work
 * without the browser). Drag it to any corner; drag its inner corner to resize (the width is kept per shape in this
 * browser); a click opens the tab in the Browser page. Its arrow, or a drag against the left or right edge, folds it
 * into a small tab at that edge (`store.pipFolds`, for the turn; lib/pip.ts), and that tab brings it back.
 */
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { ArrowLineLeft, ArrowLineRight, Globe } from '@phosphor-icons/react'
import { folds, sideOf, type PipState, type Side } from '../lib/pip'
import { store, useStore } from '../lib/store'
import { CONNECTING, useTabStream } from './BrowserPage'
import { cx } from './kit'
import { navigate } from './nav'

const MARGIN = 16
const SIZE_KEY = 'krewd.pip'
const MIN = { wide: 200, tall: 120 }
/** The edge tab's touch area (its styles are in styles.css, .pip-tab). */
const TAB_HEIGHT = 60
/** As long as the view takes to go into its tab. */
const FOLD_MS = 240
/** A mouse needs the chat's scrollbar, also one that shows only while scrolling (a Mac's): the tab stands beside it. */
const HOVERS = matchMedia('(hover: hover) and (pointer: fine)')
const SCROLLBAR = 12

interface Saved { wide: number; tall: number; x: 0 | 1; y: 0 | 1 }

function readSaved(): Saved {
  try {
    const s = JSON.parse(localStorage.getItem(SIZE_KEY) ?? '{}')
    return { wide: Number(s.wide) || 340, tall: Number(s.tall) || 170, x: s.x === 0 ? 0 : 1, y: s.y === 1 ? 1 : 0 }
  } catch {
    return { wide: 340, tall: 170, x: 1, y: 0 }
  }
}

/** The tab's picture, live while it is on the page, and what it says about itself. [onRatio]: the tab's shape. */
function LivePicture({ tabId, label, live, onRatio }: { tabId: string; label: string; live: boolean; onRatio: (r: number) => void }) {
  const high = useStore((s) => !!s.prefs.browser_high_quality)
  const canvas = useRef<HTMLCanvasElement>(null)
  const status = useTabStream(tabId, canvas, high, () => store.pipGone(tabId))  // no full-size frames: it is small
  // Connecting (no picture yet), Reconnecting (a few failed tries), then why it stays down.
  const connecting = status === CONNECTING
  // The tab's shape comes with its frames (a phone-layout tab is tall); before the first one the canvas is blank.
  const drawn = !connecting
  useEffect(() => {
    const c = canvas.current
    if (!c || !drawn) return
    const watch = new ResizeObserver(() => { if (c.width && c.height) onRatio(c.width / c.height) })
    watch.observe(c)
    return () => watch.disconnect()
  }, [drawn, onRatio])
  return <>
    <canvas ref={canvas} width={1600} height={900} className={status && !connecting ? 'dim' : undefined} />
    {connecting && <div className="pip-status"><span className="spinner" /></div>}
    <div className="pip-label">
      {(status || live) && <span className={`dot${status ? ' off' : ''}`} />}
      <span className="ellipsis">{connecting ? 'Connecting…' : status ?? label}</span>
    </div>
  </>
}

export function BrowserPip({ chatId, pip, label, live, top, bottom }: { chatId: string; pip: PipState; label: string; live: boolean; top: number; bottom: number }) {
  const { tab: tabId, folded } = pip
  const self = useRef<HTMLDivElement>(null)
  const view = useRef<HTMLDivElement>(null)
  const edge = useRef<HTMLButtonElement>(null)
  const [saved, setSaved] = useState(readSaved)
  const [ratio, setRatio] = useState(16 / 9)
  const [area, setArea] = useState({ w: 0, h: 0, bar: 0 })
  /** Where a drag has the view, and whether letting go there folds it. */
  const [drag, setDrag] = useState<{ x: number; y: number; fold: boolean } | null>(null)
  const [width, setWidth] = useState<number | null>(null)  // while resizing
  /** Its way into the tab ('in', then it is gone and its stream with it) and out of it again. */
  const [way, setWay] = useState<'in' | 'out' | null>(null)
  const [was, setWas] = useState(!!folded)
  if (was !== !!folded) {
    setWas(!!folded)
    setWay(folded ? 'in' : 'out')
  }
  /** Where a drag let go of it: it goes into the tab from there. */
  const leftAt = useRef<{ x: number; y: number } | null>(null)

  useEffect(() => { localStorage.setItem(SIZE_KEY, JSON.stringify(saved)) }, [saved])
  useEffect(() => {
    if (!way) return
    const t = setTimeout(() => setWay(null), FOLD_MS)
    return () => clearTimeout(t)
  }, [way])
  useLayoutEffect(() => {
    const parent = self.current?.parentElement
    if (!parent) return
    const thread = parent.querySelector<HTMLElement>('.timeline')
    const watch = new ResizeObserver(() => setArea({ w: parent.clientWidth, h: parent.clientHeight, bar: thread ? thread.offsetWidth - thread.clientWidth : 0 }))
    watch.observe(parent)
    if (thread) watch.observe(thread) // its scrollbar comes and goes with the text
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
  const place = drag ?? (way === 'in' ? leftAt.current : null) ?? { x: saved.x * maxX, y: saved.y * maxY }
  const { x, y } = place
  /** The edge it folds to: where its arrow and its tab stand. */
  const facing: Side = drag ? sideOf(MARGIN + drag.x, w, area.w) : folded?.side ?? (saved.x ? 'right' : 'left')

  const fold = (to: Side, from: { x: number; y: number }) => {
    // The keyboard goes with it: from the arrow to the tab, and back in unfold.
    const focused = !!view.current?.contains(document.activeElement)
    leftAt.current = from
    setSaved((s) => ({ ...s, x: to === 'right' ? 1 : 0 }))
    store.foldPip(chatId, to, top + MARGIN + from.y + h / 2)
    if (focused) requestAnimationFrame(() => edge.current?.focus({ preventScroll: true }))
  }
  const unfold = () => {
    const at = document.activeElement
    // On a phone the live view is away while the owner writes: showing it ends that.
    if (at instanceof HTMLElement && at !== edge.current) at.blur()
    store.unfoldPip(chatId)
    if (at === edge.current) requestAnimationFrame(() => view.current?.focus({ preventScroll: true }))
  }

  // A phone's own swipe from the edge (Safari's back) must not start on the live view. Pointer events come all the same.
  const shown = !folded || way === 'in'
  useEffect(() => {
    const el = view.current
    if (!el) return
    const hold = (e: TouchEvent) => { if (e.cancelable && !(e.target as Element).closest('button')) e.preventDefault() }
    el.addEventListener('touchstart', hold, { passive: false })
    return () => el.removeEventListener('touchstart', hold)
  }, [shown])

  // Moving: a press that moves more than a few pixels drags (to the nearest corner, or against an edge into its tab);
  // one that does not opens.
  const press = (e: React.PointerEvent) => {
    if ((e.target as Element).closest('button, .pip-resize') || e.button !== 0 || !e.isPrimary) return
    const el = e.currentTarget as HTMLElement
    el.setPointerCapture(e.pointerId)
    const from = { px: e.clientX, py: e.clientY, x, y }
    const chatLeft = el.offsetParent?.getBoundingClientRect().left ?? 0
    let at: { x: number; y: number; fold: boolean } | null = null
    const move = (m: PointerEvent) => {
      if (m.pointerId !== e.pointerId) return
      const dx = m.clientX - from.px
      const dy = m.clientY - from.py
      if (!at && Math.hypot(dx, dy) < 5) return
      const left = from.x + dx
      const ready = folds(MARGIN + left, w, area.w, m.clientX - chatLeft, dx)
      if (ready && !at?.fold) navigator.vibrate?.(10)
      at = { x: left, y: Math.min(Math.max(0, from.y + dy), maxY), fold: ready }
      setDrag(at)
    }
    const end = (u: PointerEvent) => {
      if (u.pointerId !== e.pointerId) return
      el.removeEventListener('pointermove', move)
      el.removeEventListener('pointerup', end)
      el.removeEventListener('pointercancel', end)
      setDrag(null)
      // Taken over by the phone (its own swipe, a second app): the view goes back to its corner.
      if (u.type === 'pointercancel') return
      if (!at) return navigate(`/browser/${tabId}`)
      const to = sideOf(MARGIN + at.x, w, area.w)
      setSaved((s) => ({ ...s, x: to === 'right' ? 1 : 0, y: at!.y > maxY / 2 ? 1 : 0 }))
      if (at.fold) fold(to, at)
    }
    el.addEventListener('pointermove', move)
    el.addEventListener('pointerup', end)
    el.addEventListener('pointercancel', end)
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

  // The tab at the edge: at the height the view was folded at, inside the room the title and the message box leave.
  const highest = top + TAB_HEIGHT / 2
  const middle = Math.min(Math.max(folded?.y ?? top + MARGIN + y + h / 2, highest), Math.max(highest, area.h - bottom - TAB_HEIGHT / 2))
  const beside = facing === 'right' ? (HOVERS.matches ? Math.max(area.bar, SCROLLBAR) : area.bar) : 0
  // Folding, the view shrinks into the tab.
  const into = way === 'in' ? {
    transform: `translate(${(facing === 'right' ? area.w - beside - 10 : 10) - (MARGIN + x + w / 2)}px, ${middle - (top + MARGIN + y + h / 2)}px) scale(0.12)`,
  } : undefined
  const Arrow = facing === 'right' ? ArrowLineRight : ArrowLineLeft
  const foldLabel = `Fold the live view to the ${facing} edge`

  return (
    <div ref={self} className="pip-layer" style={{ visibility: area.w ? undefined : 'hidden' }}>
      {shown && (
        <div ref={view} key={tabId} className={cx('pip', facing, drag && 'dragging', drag?.fold && 'ready', width !== null && 'sizing', way === 'in' && 'folding', way === 'out' && 'unfolding')}
          style={{ left: MARGIN + x, top: top + MARGIN + y, width: w, height: h, ...into }}
          onPointerDown={way === 'in' ? undefined : press} title="Open the tab" role="link" tabIndex={way === 'in' ? -1 : 0} aria-hidden={way === 'in' || undefined}
          onKeyDown={(e) => { if (e.key === 'Enter' && e.target === e.currentTarget) navigate(`/browser/${tabId}`) }}>
          <LivePicture tabId={tabId} label={label} live={live} onRatio={setRatio} />
          <button className="pip-fold" title={foldLabel} aria-label={foldLabel} onClick={() => fold(facing, place)}><Arrow weight="bold" /></button>
          <div className={`pip-resize ${saved.x ? 'l' : 'r'}${saved.y ? 't' : 'b'}`} onPointerDown={resize} title="Drag to resize" />
        </div>
      )}
      <button ref={edge} className={cx('pip-tab', facing, (folded || drag?.fold) && 'on', drag?.fold && 'ready')} title="Show the live view" aria-label="Show the live view"
        style={{ top: middle - TAB_HEIGHT / 2, [facing]: beside }} onClick={unfold}>
        <span><Globe />{live && <span className="dot" />}</span>
      </button>
    </div>
  )
}
