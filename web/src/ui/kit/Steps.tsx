/** An ordered scale (effort) as one thick track: tap or drag to a step. [head] is drawn over it with the step shown now, also while dragging. */
import { useRef, useState, type KeyboardEvent, type PointerEvent, type ReactNode } from 'react'
import { cx } from './cx'

export function Steps({ label, names, at, onPick, disabled, head }: {
  label: string
  names: string[]
  /** The picked step, or -1. */
  at: number
  onPick: (i: number) => void
  disabled?: boolean
  head?: (shown: number) => ReactNode
}) {
  const track = useRef<HTMLDivElement>(null)
  const [drag, setDrag] = useState<number | null>(null)
  const shown = drag ?? at
  const last = names.length - 1
  const under = (e: PointerEvent) => {
    const r = track.current!.getBoundingClientRect()
    return Math.max(0, Math.min(last, Math.floor(((e.clientX - r.left) / r.width) * names.length)))
  }
  const pick = (i: number) => { if (i !== at && i >= 0 && i <= last) onPick(i) }
  const key = (e: KeyboardEvent) => {
    const to = { ArrowRight: at + 1, ArrowUp: at + 1, ArrowLeft: at - 1, ArrowDown: at - 1, Home: 0, End: last }[e.key]
    if (to === undefined || disabled) return
    e.preventDefault()
    pick(to)
  }
  return (
    <>
      {head?.(shown)}
      <div ref={track} className={cx('step-track', disabled && 'disabled')} role="slider" tabIndex={disabled ? -1 : 0} aria-label={label} aria-disabled={disabled}
        aria-valuemin={0} aria-valuemax={last} aria-valuenow={Math.max(0, shown)} aria-valuetext={names[shown] ?? 'Not set'} onKeyDown={key}
        onPointerDown={(e) => { if (disabled || e.button) return; e.currentTarget.setPointerCapture(e.pointerId); setDrag(under(e)) }}
        onPointerMove={(e) => { if (drag !== null) setDrag(under(e)) }}
        onPointerUp={() => { if (drag !== null) { pick(drag); setDrag(null) } }}
        onPointerCancel={() => setDrag(null)}>
        {names.map((name, i) => <span key={name} title={name} className={cx(i <= shown && 'full', i === shown && 'at')}><i /></span>)}
      </div>
    </>
  )
}
