/** A row with a title, the current value and a slider under it (the phone's settings sliders). */
export function Slider({ title, hint, value, min, max, step = 1, format, disabled, onChange }: {
  title: string
  hint?: string
  value: number
  min: number
  max: number
  step?: number
  format?: (v: number) => string
  disabled?: boolean
  onChange: (v: number) => void
}) {
  const fill = ((value - min) / (max - min)) * 100
  return (
    <label className="slider-row">
      <span className="slider-head">
        <span className="grow">
          <span className="title-s">{title}</span>
          {hint && <span className="hint">{hint}</span>}
        </span>
        <span className="slider-value">{format ? format(value) : value}</span>
      </span>
      <input type="range" className="slider" min={min} max={max} step={step} value={value} disabled={disabled}
        style={{ ['--fill' as string]: `${fill}%` }} onChange={(e) => onChange(Number(e.target.value))} />
    </label>
  )
}
