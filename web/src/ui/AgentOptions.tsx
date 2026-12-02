/**
 * Whatever settings the agent advertises over ACP (model, effort, approvals, its own switches), turned into controls
 * (the app's AgentSettings.kt). Nothing here knows a model's name: the list is the agent's.
 */
import type { ConfigOption, EngineInfo } from '../lib/models'
import { orderedOptions } from '../lib/models'
import { CrewFace, lookFor, type FaceState } from './CrewFace'
import { Segments, ToggleRow } from './kit'

const ON = new Set(['on', 'enabled', 'yes', 'true'])
const OFF = new Set(['off', 'disabled', 'no', 'false'])

function toggleOf(o: ConfigOption) {
  if (o.options.length !== 2) return null
  const on = o.options.find((c) => ON.has(c.name.toLowerCase()) || ON.has(c.value.toLowerCase()))
  const off = o.options.find((c) => OFF.has(c.name.toLowerCase()) || OFF.has(c.value.toLowerCase()))
  return on && off ? { on, off } : null
}

export function AgentOptions({ options, selected, onPick, autoApprove, onAutoApprove, disabled }: {
  options: ConfigOption[]
  selected: (o: ConfigOption) => string | null | undefined
  onPick: (o: ConfigOption, value: string) => void
  autoApprove: boolean
  onAutoApprove: (v: boolean) => void
  disabled?: boolean
}) {
  return (
    <div className="agent-options">
      {orderedOptions(options).map((o) => {
        const t = toggleOf(o)
        const value = selected(o)
        if (t) return <ToggleRow key={o.id} title={o.name} hint={o.description} checked={value === t.on.value} disabled={disabled} onChange={(v) => onPick(o, v ? t.on.value : t.off.value)} />
        const label = o.category === 'model' ? 'Model' : o.category === 'thought_level' ? 'Effort' : o.category === 'mode' ? 'Approvals' : o.name
        return (
          <div key={o.id} className="option">
            <div className="sheet-label">{label}</div>
            {o.category === 'model' && o.options.length > 1 ? (
              <div className="model-cards">
                {o.options.map((c) => (
                  <button key={c.value} className={`model-card${c.value === value ? ' on' : ''}`} disabled={disabled} onClick={() => onPick(o, c.value)} title={c.description ?? undefined}>
                    <span className="title-s">{c.name}</span>
                    {c.description && <span className="hint">{c.description}</span>}
                  </button>
                ))}
              </div>
            ) : o.options.length <= 7 ? (
              <Segments label={label} value={value} disabled={disabled} onChange={(v) => onPick(o, v)}
                options={o.options.map((c) => ({ id: c.value, hint: c.description, label: o.category === 'mode' && c.name.toLowerCase() === 'default' ? 'Ask first' : c.name }))} />
            ) : (
              <select value={value ?? ''} disabled={disabled} onChange={(e) => onPick(o, e.target.value)}>
                {o.options.map((c) => <option key={c.value} value={c.value}>{c.name}</option>)}
              </select>
            )}
          </div>
        )
      })}
      <ToggleRow title="Auto-approve" hint={autoApprove ? "Krewd answers the agent's prompts for you" : 'You OK each prompt from the Krewd tab'} checked={autoApprove} onChange={onAutoApprove} disabled={disabled} />
    </div>
  )
}

export interface CrewMember { engine: EngineInfo; state: FaceState; note: string }

export function CrewPicker({ engines, selected, onPick, faces }: { engines: EngineInfo[]; selected: string | null; onPick: (id: string) => void; faces?: Record<string, FaceState> }) {
  return (
    <div className="crew-picker" role="radiogroup" aria-label="Agent">
      {engines.map((e) => (
        <button key={e.id} role="radio" aria-checked={e.id === selected} className={`crew-pick${e.id === selected ? ' on' : ''}`} onClick={() => onPick(e.id)} title={e.problem ?? undefined}>
          <CrewFace look={lookFor(e.id, engines)} state={faces?.[e.id] ?? 'idle'} size={30} animate={e.id === selected} />
          <span>{e.name}</span>
        </button>
      ))}
    </div>
  )
}
