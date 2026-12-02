/** A row of exclusive choices (one is on), as the phone's segmented buttons. */
import { cx } from './cx'

export interface Segment<T extends string> { id: T; label: string; hint?: string | null }

export function Segments<T extends string>({ options, value, onChange, label, wide, disabled }: {
  options: Segment<T>[]
  value: T | null | undefined
  onChange: (id: T) => void
  label: string
  wide?: boolean
  disabled?: boolean
}) {
  return (
    <div className={cx('segments', wide && 'wide')} role="radiogroup" aria-label={label}>
      {options.map((o) => (
        <button key={o.id} type="button" role="radio" aria-checked={o.id === value} className={o.id === value ? 'on' : ''}
          disabled={disabled} title={o.hint ?? undefined} onClick={() => onChange(o.id)}>
          {o.label}
        </button>
      ))}
    </div>
  )
}
