/**
 * Text entry. `TextField`: a labelled one-line field, or several lines with `rows` (it grows with its text up to
 * `maxRows`); `mono` for code such as a cron schedule; `hint` under it, red when `error`. `Stepper`: a small number
 * with − and + (tries, counts).
 */
import { forwardRef, type InputHTMLAttributes, type ReactNode } from 'react'
import { Minus, Plus } from '@phosphor-icons/react'
import { cx } from './cx'
import { IconButton } from './Button'

type Native = Omit<InputHTMLAttributes<HTMLInputElement>, 'onChange' | 'value'>

export interface TextFieldProps extends Native {
  label?: string
  value: string
  onChange: (value: string) => void
  /** Several lines (a textarea) of at least this many rows. */
  rows?: number
  mono?: boolean
  hint?: ReactNode
  error?: boolean
  /** Shown at the end of the field's label row (a menu of presets, a count). */
  aside?: ReactNode
}

export const TextField = forwardRef<HTMLInputElement & HTMLTextAreaElement, TextFieldProps>(function TextField(
  { label, value, onChange, rows, mono, hint, error, aside, className, ...rest }, ref,
) {
  const common = { className: cx(mono && 'mono'), value, 'aria-invalid': error || undefined }
  return (
    <label className={cx('field', error && 'bad', className)}>
      {(label || aside) && <span className="field-label"><span className="grow">{label}</span>{aside}</span>}
      {rows
        ? <textarea ref={ref} rows={rows} {...common} placeholder={rest.placeholder} disabled={rest.disabled} maxLength={rest.maxLength}
            autoFocus={rest.autoFocus} spellCheck={rest.spellCheck} onChange={(e) => onChange(e.target.value)} />
        : <input ref={ref} {...rest} {...common} onChange={(e) => onChange(e.target.value)} />}
      {hint && <span className="field-hint">{hint}</span>}
    </label>
  )
})

export function Stepper({ value, min, max, onChange, label }: { value: number; min: number; max: number; onChange: (v: number) => void; label: string }) {
  return (
    <span className="stepper" role="group" aria-label={label}>
      <IconButton size="s" label="Fewer" disabled={value <= min} onClick={() => onChange(Math.max(min, value - 1))}><Minus /></IconButton>
      <span className="stepper-value">{value}</span>
      <IconButton size="s" label="More" disabled={value >= max} onClick={() => onChange(Math.min(max, value + 1))}><Plus /></IconButton>
    </span>
  )
}
