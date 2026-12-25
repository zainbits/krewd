/** A menu that comes up from the bottom edge (what holding a finger on a row opens): `MenuItem`s under a title. */
import type { ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { Scrim } from './Dialog'
import { Menu } from './Menu'

export function ActionSheet({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  return createPortal(
    <Scrim onClose={onClose}>
      <div className="action-sheet" onClick={(e) => { e.stopPropagation(); onClose() }}><Menu label={title}>{children}</Menu></div>
    </Scrim>, document.body)
}
