/**
 * Whatever settings the agent advertises over ACP (model, effort, approvals, its own switches), turned into controls: the
 * model as a headline that opens the list, effort as a track under it, approvals as icons, and every switch as a tile.
 * Nothing here knows a model's name: the list is the agent's (lib/agentOptions.ts sorts it).
 */
import { useEffect, useRef, useState, type ReactNode } from 'react'
import { CaretDown, CaretLeft, Check, Eye, FolderSimple, Gauge, Hand, Lightning, ListChecks, LockOpen, MagicWand, PencilSimple, ShieldCheck, SlidersHorizontal } from '@phosphor-icons/react'
import { splitModels, toggleOf } from '../lib/agentOptions'
import type { ConfigChoice, ConfigOption, EngineInfo } from '../lib/models'
import { orderedOptions } from '../lib/models'
import { CrewFace, lookFor, type FaceState } from './CrewFace'
import { IconSegments, Segments, Steps, ToggleTile, cx } from './kit'

/** By the ids Claude Code and Codex use; a mode of another agent shows its first letter. */
const MODE_ICONS: Record<string, ReactNode> = {
  default: <Hand />, acceptEdits: <PencilSimple />, plan: <ListChecks />, auto: <MagicWand />, bypassPermissions: <LockOpen />,
  'read-only': <Eye />, 'workspace-write': <FolderSimple />, agent: <MagicWand />, 'agent-full-access': <LockOpen />,
}
const TILE_ICONS: Record<string, ReactNode> = { ultracode: <Lightning />, 'fast-mode': <Gauge />, collaboration_mode: <ListChecks /> }
const modeIcon = (c: ConfigChoice) => MODE_ICONS[c.value] ?? <b className="letter">{c.name.slice(0, 1).toUpperCase()}</b>
/** "Default" means the agent asks before acting; say that instead. */
const modeName = (c: ConfigChoice) => (c.name.toLowerCase() === 'default' ? 'Ask first' : c.name)
/** Whether these names fit side by side in one bar on a phone. */
const fitsBar = (o: ConfigOption) => o.options.reduce((n, c) => n + c.name.length + 3, 0) <= 36
const AUTO = 'krewd:auto-approve'

export function AgentOptions({ options, selected, onPick, autoApprove, onAutoApprove, disabled }: {
  options: ConfigOption[]
  selected: (o: ConfigOption) => string | null | undefined
  /** May return a promise: the pick shows until it is settled, then what [selected] says. */
  onPick: (o: ConfigOption, value: string) => unknown
  autoApprove: boolean
  onAutoApprove: (v: boolean) => unknown
  disabled?: boolean
}) {
  const [listing, setListing] = useState(false)
  const [held, setHeld] = useState<Record<string, string>>({})
  const hold = (id: string, value: string, sent: unknown) => {
    setHeld((h) => ({ ...h, [id]: value }))
    void Promise.resolve(sent).catch(() => {}).then(() => setHeld((h) => { if (h[id] !== value) return h; const { [id]: _, ...rest } = h; return rest }))
  }
  const valueOf = (o: ConfigOption) => held[o.id] ?? selected(o)
  const pick = (o: ConfigOption, value: string) => { if (value !== valueOf(o)) hold(o.id, value, onPick(o, value)) }

  const all = orderedOptions(options)
  const model = all.find((o) => o.category === 'model')
  const effort = all.find((o) => o.category === 'thought_level')
  const mode = all.find((o) => o.category === 'mode')
  const others = all.filter((o) => o !== model && o !== effort && o !== mode)
  const auto = held[AUTO] !== undefined ? held[AUTO] === 'on' : autoApprove
  const back = useRef<HTMLButtonElement>(null)
  const wasListing = useRef(false)
  useEffect(() => { if (wasListing.current && !listing) back.current?.focus({ preventScroll: true }); wasListing.current = listing }, [listing])

  if (listing && model) return <ModelList option={model} value={valueOf(model)} disabled={disabled} onBack={() => setListing(false)} onPick={(v) => { pick(model, v); setListing(false) }} />

  const modelName = model && (model.options.find((c) => c.value === valueOf(model))?.name ?? valueOf(model) ?? 'Model')
  const head = (step: number) => (
    <div className="agent-head">
      {model && (model.options.length > 1
        ? <button ref={back} type="button" className="agent-model" disabled={disabled} aria-label={`Model: ${modelName}. Change it`} onClick={() => setListing(true)}><span className="ellipsis">{modelName}</span><CaretDown /></button>
        : <span className="agent-model"><span className="ellipsis">{modelName}</span></span>)}
      {effort && <span className="agent-effort"><b>{effort.options[step]?.name ?? 'No'}</b> effort</span>}
    </div>
  )
  return (
    <div className="agent-options">
      {(model || effort) && (
        <div className="agent-hero">
          {effort
            ? <Steps label="Effort" names={effort.options.map((c) => c.name)} at={effort.options.findIndex((c) => c.value === valueOf(effort))} disabled={disabled} onPick={(i) => pick(effort, effort.options[i].value)} head={head} />
            : head(-1)}
        </div>
      )}
      {mode && (
        <IconSegments label="Approvals" value={valueOf(mode)} disabled={disabled} onChange={(v) => pick(mode, v)}
          options={mode.options.map((c) => ({ id: c.value, name: modeName(c), hint: c.description, icon: modeIcon(c) }))} />
      )}
      {others.filter((o) => !toggleOf(o)).map((o) => (
        <div key={o.id} className="option">
          <div className="sheet-label">{o.name}</div>
          {fitsBar(o)
            ? <Segments label={o.name} value={valueOf(o)} disabled={disabled} onChange={(v) => pick(o, v)} options={o.options.map((c) => ({ id: c.value, hint: c.description, label: c.name }))} />
            : <select aria-label={o.name} value={valueOf(o) ?? ''} disabled={disabled} onChange={(e) => pick(o, e.target.value)}>{o.options.map((c) => <option key={c.value} value={c.value}>{c.name}</option>)}</select>}
        </div>
      ))}
      <div className="toggle-tiles">
        {others.map((o) => {
          const t = toggleOf(o)
          if (!t) return null
          const on = valueOf(o) === t.on.value
          return <ToggleTile key={o.id} icon={TILE_ICONS[o.id] ?? <SlidersHorizontal />} title={o.name.replace(/ mode$/i, '')} state={(on ? t.on : t.off).name} hint={o.description} checked={on} disabled={disabled}
            onChange={(v) => pick(o, (v ? t.on : t.off).value)} />
        })}
        <ToggleTile icon={<ShieldCheck />} title="Auto-approve" state={auto ? 'On' : 'Off'} hint={auto ? "Krewd answers the agent's prompts for you" : 'You OK each prompt from the Krewd tab'} checked={auto} disabled={disabled}
          onChange={(v) => hold(AUTO, v ? 'on' : 'off', onAutoApprove(v))} />
      </div>
    </div>
  )
}

/** The agent's models in the settings' place, with the older versions folded away. */
function ModelList({ option, value, disabled, onPick, onBack }: { option: ConfigOption; value: string | null | undefined; disabled?: boolean; onPick: (value: string) => void; onBack: () => void }) {
  const { current, older } = splitModels(option.options)
  const [unfolded, setUnfolded] = useState(older.some((c) => c.value === value))
  const top = useRef<HTMLButtonElement>(null)
  useEffect(() => { top.current?.focus({ preventScroll: true }); top.current?.scrollIntoView({ block: 'nearest' }) }, [])
  const rows = (list: ConfigChoice[]) => (
    <div className="pick-list" role="radiogroup" aria-label="Model">
      {list.map((c) => (
        <button key={c.value} type="button" role="radio" aria-checked={c.value === value} className={cx(c.value === value && 'on')} disabled={disabled} onClick={() => onPick(c.value)}>
          <span className="grow min0 col"><span className="title-s ellipsis">{c.name}</span>{c.description && c.description !== c.name && <span className="hint two-lines">{c.description}</span>}</span>
          {c.value === value && <Check />}
        </button>
      ))}
    </div>
  )
  return (
    <div className="agent-options model-page">
      <button ref={top} type="button" className="page-back" aria-label="Back to the settings" onClick={onBack}><CaretLeft /> Model</button>
      {rows(current)}
      {older.length > 0 && <button type="button" className={cx('fold-older', unfolded && 'open')} aria-expanded={unfolded} onClick={() => setUnfolded(!unfolded)}>{older.length} older model{older.length === 1 ? '' : 's'} <CaretDown /></button>}
      {unfolded && older.length > 0 && rows(older)}
    </div>
  )
}

/** The agents as faces, for the bottom panel's head. */
export function CrewFaces({ engines, selected, onPick, faces }: { engines: EngineInfo[]; selected: string | null; onPick: (id: string) => void; faces?: Record<string, FaceState> }) {
  return (
    <div className="crew-faces" role="radiogroup" aria-label="Agent">
      {engines.map((e) => (
        <button key={e.id} type="button" role="radio" aria-checked={e.id === selected} aria-label={e.name} title={e.problem ? `${e.name}: ${e.problem}` : e.name} className={cx(e.id === selected && 'on')} onClick={() => onPick(e.id)}>
          <CrewFace look={lookFor(e.id, engines)} state={faces?.[e.id] ?? 'idle'} size={26} animate={e.id === selected} />
        </button>
      ))}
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
