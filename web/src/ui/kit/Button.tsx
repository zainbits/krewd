/**
 * Buttons. Every button in the app is one of these, so they look and behave the same:
 * - `Button`: a labelled action. Variants: `primary` (the one main action), `tonal` (the usual), `text` (quiet),
 *   `needs` (the owner is asked for something), `danger` (deletes), `link` (a small inline action in text).
 *   Sizes: `m` (40px), `s` (32px, in rows and headers), `l` (52px, full width, one per page).
 * - `IconButton`: an icon only; `label` is its tooltip and accessible name. Sizes `m` (40), `s` (30), `xs` (20).
 * - `Pill`: a small rounded control that shows a current choice (opens a menu).
 */
import { forwardRef, type ButtonHTMLAttributes, type ReactNode } from 'react'
import { cx } from './cx'

type Native = Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'type'>

export interface ButtonProps extends Native {
  variant?: 'primary' | 'tonal' | 'text' | 'needs' | 'danger' | 'link'
  size?: 'm' | 's' | 'l'
  /** As wide as its container. */
  full?: boolean
  icon?: ReactNode
  /** Submits its form (Enter in a field presses it); every other button is type="button". */
  submit?: boolean
}

export const Button = forwardRef<HTMLButtonElement, ButtonProps>(function Button(
  { variant = 'tonal', size = 'm', full, icon, submit, className, children, ...rest }, ref,
) {
  const base = variant === 'link' ? 'text-btn' : cx('btn', variant, size === 's' && 'small-btn', size === 'l' && 'big')
  return <button ref={ref} type={submit ? 'submit' : 'button'} className={cx(base, full && 'full', className)} {...rest}>{icon}{children}</button>
})

export interface IconButtonProps extends Native {
  /** The tooltip and the accessible name. */
  label: string
  size?: 'm' | 's' | 'xs'
  /** Shown pressed (a menu it opens is open, a mode it toggles is on). */
  active?: boolean
  children: ReactNode
}

export const IconButton = forwardRef<HTMLButtonElement, IconButtonProps>(function IconButton(
  { label, size = 'm', active, className, children, ...rest }, ref,
) {
  return (
    <button ref={ref} type="button" title={label} aria-label={label} aria-pressed={active}
      className={cx('icon-btn', size === 's' && 'small', size === 'xs' && 'tiny', active && 'active', className)} {...rest}>
      {children}
    </button>
  )
})

export const Pill = forwardRef<HTMLButtonElement, Native & { children: ReactNode }>(function Pill({ className, children, ...rest }, ref) {
  return <button ref={ref} type="button" className={cx('pill', className)} {...rest}>{children}</button>
})
