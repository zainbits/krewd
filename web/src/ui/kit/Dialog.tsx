/**
 * Something over the whole page: `Scrim` dims it and closes on a click outside or Esc; `Dialog` is the usual card
 * in it (a head with the title, its actions and a close button, then a scrolling body).
 */
import { useEffect, type ReactNode } from 'react'
import { X } from '@phosphor-icons/react'
import { cx } from './cx'
import { IconButton } from './Button'

export function Scrim({ onClose, top, children }: { onClose: () => void; top?: boolean; children: ReactNode }) {
  useEffect(() => {
    const key = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose() }
    window.addEventListener('keydown', key)
    return () => window.removeEventListener('keydown', key)
  }, [onClose])
  return <div className={cx('modal-scrim', top && 'top')} onClick={onClose}>{children}</div>
}

export function Dialog({ title, actions, onClose, className, children }: { title: string; actions?: ReactNode; onClose: () => void; className?: string; children: ReactNode }) {
  return (
    <Scrim onClose={onClose}>
      <div className={cx('modal', className)} role="dialog" aria-label={title} onClick={(e) => e.stopPropagation()}>
        <div className="modal-head">
          <span className="title-m grow ellipsis">{title}</span>
          {actions}
          <IconButton label="Close (Esc)" onClick={onClose}><X /></IconButton>
        </div>
        <div className="modal-body">{children}</div>
      </div>
    </Scrim>
  )
}
