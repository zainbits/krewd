/** A small switch as a tile: an icon, its name and what it is set to, filled when on. Tiles stand two in a row (`.toggle-tiles`). */
import type { ReactNode } from 'react'
import { cx } from './cx'

export function ToggleTile({ icon, title, state, hint, checked, onChange, disabled }: {
  icon: ReactNode; title: string; state: string; hint?: string | null; checked: boolean; onChange: (v: boolean) => void; disabled?: boolean
}) {
  return (
    <button type="button" role="switch" aria-checked={checked} aria-label={`${title}: ${state}`} title={hint ?? undefined} className={cx('toggle-tile', checked && 'on')} disabled={disabled} onClick={() => onChange(!checked)}>
      {icon}
      <span className="min0 col"><b className="ellipsis">{title}</b><span className="ellipsis">{state}</span></span>
    </button>
  )
}
