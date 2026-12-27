/**
 * What opens in a `Popover`: a `Menu` of `MenuItem`s (an icon, a label, an optional hint, a check for the current
 * choice), or a `PopCard` (a small card: a heading line, then anything). Both are glass, as the phone's cards.
 */
import type { ReactNode } from 'react'
import { Check } from '@phosphor-icons/react'
import { cx } from './cx'

export function Menu({ label, about, children, wide }: { label?: string; about?: string; children: ReactNode; wide?: boolean }) {
  return (
    <div className={cx('menu', wide && 'wide')} role="menu">
      {label && <div className="menu-label">{about ? <b>{label}</b> : label}</div>}
      {about && <div className="menu-label about">{about}</div>}
      {children}
    </div>
  )
}

export function MenuItem({ icon, hint, aside, checked, danger, onClick, children }: {
  icon?: ReactNode
  hint?: string
  /** Small, at the end of the line (a count). */
  aside?: ReactNode
  /** Set (true or false) for a choice among several: the current one shows a check. */
  checked?: boolean
  danger?: boolean
  onClick: () => void
  children: ReactNode
}) {
  return (
    <button type="button" role={checked === undefined ? 'menuitem' : 'menuitemradio'} aria-checked={checked}
      className={cx(danger && 'danger')} onClick={onClick}>
      {checked !== undefined && <span className="check">{checked && <Check />}</span>}
      {icon}
      {hint ? <span><b>{children}</b><br /><span className="muted">{hint}</span></span> : <span className="menu-text">{children}</span>}
      {aside !== undefined && <span className="menu-aside">{aside}</span>}
    </button>
  )
}

export function PopCard({ label, title, aside, children }: { label: string; title?: ReactNode; aside?: ReactNode; children: ReactNode }) {
  return (
    <div className="pop-card" role="dialog" aria-label={label}>
      {(title || aside) && <div className="pop-head"><span className="label-caps grow">{title}</span>{aside}</div>}
      {children}
    </div>
  )
}
