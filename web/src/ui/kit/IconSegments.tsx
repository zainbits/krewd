/**
 * Exclusive choices with long names in one line: an icon each, and only the picked one says its name. What another one is
 * shows over the line while the mouse is on it or a finger holds it (letting go picks nothing).
 */
import { useRef, useState, type ReactNode, type TouchEvent } from 'react'
import { cx } from './cx'
import { useLongPress } from './useLongPress'

export interface IconSegment { id: string; name: string; hint?: string | null; icon: ReactNode }

export function IconSegments({ options, value, onChange, label, disabled }: {
  options: IconSegment[]
  value: string | null | undefined
  onChange: (id: string) => void
  label: string
  disabled?: boolean
}) {
  const [tip, setTip] = useState<string | null>(null)
  const touched = useRef<string | null>(null)
  const idAt = (t: EventTarget) => (t as Element).closest<HTMLElement>('[data-choice]')?.dataset.choice ?? null
  const hold = useLongPress(() => setTip(touched.current))
  const about = options.find((o) => o.id === tip)
  return (
    <div className="icon-segments" role="radiogroup" aria-label={label} {...hold}
      onTouchStart={(e: TouchEvent) => { touched.current = idAt(e.target); hold.onTouchStart(e) }}
      onTouchEnd={(e: TouchEvent) => { hold.onTouchEnd(e); setTip(null) }}
      onTouchCancel={() => { hold.onTouchCancel(); setTip(null) }}
      onContextMenu={(e) => { touched.current = idAt(e.target); hold.onContextMenu(e) }}>
      {options.map((o) => (
        <button key={o.id} type="button" role="radio" data-choice={o.id} aria-checked={o.id === value} aria-label={o.name} className={cx(o.id === value && 'on')} disabled={disabled}
          onPointerEnter={(e) => { if (e.pointerType === 'mouse') setTip(o.id) }} onPointerLeave={(e) => { if (e.pointerType === 'mouse') setTip(null) }}
          onClick={() => { if (o.id !== value) onChange(o.id) }}>
          {o.icon}{o.id === value && <span className="ellipsis">{o.name}</span>}
        </button>
      ))}
      {about && <div className="tip" role="tooltip"><b>{about.name}</b>{about.hint && about.hint !== about.name && <span>{about.hint}</span>}</div>}
    </div>
  )
}
