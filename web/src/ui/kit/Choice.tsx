/** A big choice in a dialog: what it does in a few words, and what follows from it under them. `main` for the usual one. */
import type { ReactNode } from 'react'
import { cx } from './cx'

export function Choice({ children, hint, main, disabled, busy, onClick }: {
  children: ReactNode; hint?: string | null; main?: boolean; disabled?: boolean; busy?: boolean; onClick: () => void
}) {
  return (
    <button type="button" className={cx('choice', main && 'main')} disabled={disabled || busy} onClick={onClick}>
      <span className="grow"><b>{children}</b>{hint && <span className="choice-hint">{hint}</span>}</span>
      {busy && <span className="spinner" />}
    </button>
  )
}
