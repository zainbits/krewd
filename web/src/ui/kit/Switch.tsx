/** An on/off switch, and a whole row (title, hint, switch) that toggles it. */
export function Switch({ checked, onChange, disabled, label }: { checked: boolean; onChange: (v: boolean) => void; disabled?: boolean; label: string }) {
  return (
    <button type="button" role="switch" aria-checked={checked} aria-label={label} className={`switch${checked ? ' on' : ''}`} disabled={disabled} onClick={() => onChange(!checked)}>
      <span />
    </button>
  )
}

export function ToggleRow({ title, hint, checked, onChange, disabled }: { title: string; hint?: string | null; checked: boolean; onChange: (v: boolean) => void; disabled?: boolean }) {
  return (
    <div className="toggle-row" onClick={() => !disabled && onChange(!checked)}>
      <div className="grow">
        <div className="title-s">{title}</div>
        {hint && <div className="hint">{hint}</div>}
      </div>
      <span onClick={(e) => e.stopPropagation()}><Switch checked={checked} onChange={onChange} disabled={disabled} label={title} /></span>
    </div>
  )
}
