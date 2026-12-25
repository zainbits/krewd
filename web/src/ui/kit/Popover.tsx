/**
 * A trigger with something that opens next to it (a `Menu`, a `PopCard`). The open part is drawn in a layer over the
 * whole page (a portal), placed by the trigger; so it is never clipped by a scrolling box, and its glass blurs the
 * page behind it (a glass surface inside another glass surface would only see its parent, and look see-through).
 * It closes on a click outside, on Esc, and leaves the trigger itself to toggle it.
 */
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type CSSProperties, type ReactNode } from 'react'
import { createPortal } from 'react-dom'

export type Placement = 'down-start' | 'down-end' | 'up-start' | 'up-end'
const GAP = 8
const EDGE = 8

export function Popover({ open, onClose, trigger, placement = 'down-start', children }: {
  open: boolean
  onClose: () => void
  trigger: ReactNode
  placement?: Placement
  children: ReactNode
}) {
  const anchor = useRef<HTMLSpanElement>(null)
  const layer = useRef<HTMLDivElement>(null)
  const [style, setStyle] = useState<CSSProperties>({ visibility: 'hidden' })

  const place = useCallback(() => {
    const a = anchor.current?.getBoundingClientRect()
    const f = layer.current?.getBoundingClientRect()
    if (!a || !f) return
    const vw = window.innerWidth
    const vh = window.innerHeight
    const up = placement.startsWith('up')
    const end = placement.endsWith('end')
    let left = end ? a.right - f.width : a.left
    left = Math.max(EDGE, Math.min(left, vw - f.width - EDGE))
    const s: CSSProperties = { left }
    // Placed from the top either way: with a phone's keyboard open, the page's bottom is not where it seems.
    if (up) s.top = Math.max(EDGE, a.top - GAP - f.height)
    else s.top = Math.min(a.bottom + GAP, Math.max(EDGE, vh - f.height - EDGE))
    setStyle(s)
  }, [placement])

  useLayoutEffect(() => {
    if (!open) { setStyle({ visibility: 'hidden' }); return }
    place()
  }, [open, place])

  useEffect(() => {
    if (!open) return
    const down = (e: PointerEvent) => {
      const t = e.target as Node
      if (!anchor.current?.contains(t) && !layer.current?.contains(t)) onClose()
    }
    const key = (e: KeyboardEvent) => { if (e.key === 'Escape') { e.stopPropagation(); onClose() } }
    const moved = () => place()
    document.addEventListener('pointerdown', down)
    document.addEventListener('keydown', key)
    window.addEventListener('resize', moved)
    window.addEventListener('scroll', moved, true)
    const watch = new ResizeObserver(moved)
    if (layer.current) watch.observe(layer.current)
    return () => {
      document.removeEventListener('pointerdown', down)
      document.removeEventListener('keydown', key)
      window.removeEventListener('resize', moved)
      window.removeEventListener('scroll', moved, true)
      watch.disconnect()
    }
  }, [open, onClose, place])

  return (
    <span ref={anchor} className="popover-anchor">
      {trigger}
      {open && createPortal(<div ref={layer} className="popover-layer" data-popover style={style}>{children}</div>, document.body)}
    </span>
  )
}

/** True when an event happened inside an open popover (for other "click outside" handlers to ignore it). */
export const inPopover = (target: EventTarget | null) => target instanceof Element && !!target.closest('[data-popover]')
