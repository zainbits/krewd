/**
 * A chip: a file, a chat or a tab shown inline (one line, cut off with an ellipsis). With `onClick` it is a button;
 * with `onRemove` it gets a small x; `selected` shows it picked (a filter). `tone`: `failed` (red), `busy` (dimmed while uploading), `onColor` (on a
 * coloured surface such as a message bubble).
 */
import type { ReactNode } from 'react'
import { X } from '@phosphor-icons/react'
import { cx } from './cx'
import { IconButton } from './Button'

export function Chip({ icon, children, meta, tone, title, onClick, onRemove, disabled, className, trailing, selected }: {
  icon?: ReactNode
  children: ReactNode
  /** Quiet text after the label (a size, a state). */
  meta?: ReactNode
  tone?: 'failed' | 'busy' | 'onColor'
  title?: string
  onClick?: () => void
  onRemove?: () => void
  disabled?: boolean
  className?: string
  /** Shown last, after the meta (a chevron for a chip that opens something). */
  trailing?: ReactNode
  /** Picked, as one of a set of filters (shown in the secondary container colour, aria-pressed). */
  selected?: boolean
}) {
  const cls = cx('chip', tone === 'failed' && 'failed', tone === 'busy' && 'uploading', tone === 'onColor' && 'on-bubble', selected && 'selected', className)
  const body = (
    <>
      {icon}
      <span className="ellipsis">{children}</span>
      {meta != null && <span className="muted nowrap">{meta}</span>}
      {trailing}
      {onRemove && <IconButton size="xs" label="Remove" onClick={(e) => { e.stopPropagation(); onRemove() }}><X /></IconButton>}
    </>
  )
  return onClick
    ? <button type="button" className={cls} title={title} disabled={disabled} onClick={onClick} aria-pressed={selected}>{body}</button>
    : <span className={cls} title={title}>{body}</span>
}

export const Chips = ({ children }: { children: ReactNode }) => <div className="chips">{children}</div>
