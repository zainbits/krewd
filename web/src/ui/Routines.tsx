/**
 * Routines (the app's RoutinesScreen.kt): the list with what runs next and New routine, and a routine's overview
 * (schedule with skips and what comes next, instructions, notes, agent, latest runs) with Run now, Pause/Resume and
 * its chat. Each section edits on its own (schedule, instructions, notes, agent; rename, skip and delete from the
 * menu); only a new routine shows the whole editor. Schedules are checked on the server as you type.
 */
import { useEffect, useMemo, useState } from 'react'
import { ArrowLeft, Play, Pause, ChatsCircle, PencilSimple, DotsThree, Trash, Plus, X, CalendarX, TextAa } from '@phosphor-icons/react'
import type { ConfigOption, Routine, RoutineTrigger } from '../lib/models'
import { nameOf, orderedOptions } from '../lib/models'
import { store, useStore } from '../lib/store'
import { dayOf, shortAge, shortTime } from '../lib/format'
import { AgentOptions, CrewPicker } from './AgentOptions'
import { CrewFace, lookFor } from './CrewFace'
import { Markdown } from './Markdown'
import { goBack, navigate } from './nav'
import { usePhone } from '../lib/device'
import { SectionTitle } from './Home'
import { ReminderSection } from './Reminders'
import { Button, Dialog, IconButton, Menu, MenuItem, Popover, Stepper, Switch, TextField, ToggleRow } from './kit'

type Full = Routine & { runs?: any[] }

export function RoutineList({ open }: { open: string | null }) {
  const routines = useStore((s) => s.routines)
  const engines = useStore((s) => s.engines)
  const [creating, setCreating] = useState(false)
  return (
    <div className="home">
      <header className="home-head">
        <span className="wordmark small grow">Routines</span>
        <Button size="s" icon={<Plus />} onClick={() => setCreating(true)}>New routine</Button>
      </header>
      <ReminderSection />
      <SectionTitle text="Routines" />
      {routines.length === 0 && <p className="muted empty">No routines yet. Make one with New routine, or ask an agent ("every weekday at 9:55, check in on ...").</p>}
      <div className="rows">
        {routines.map((r) => (
          <div key={r.id} className={`task-row${open === r.id ? ' open' : ''}${r.enabled ? '' : ' paused'}`} onClick={() => navigate(`/routines/${r.id}`)} role="link" tabIndex={0}>
            <CrewFace look={lookFor(r.engine, engines)} state={r.session_status === 'running' ? 'thinking' : r.enabled ? 'idle' : 'asleep'} size={28} animate={false} />
            <div className="grow col min0">
              <div className="row-title"><span className="ellipsis">{r.title}</span></div>
              <div className="small preview ellipsis">{r.enabled ? r.schedule_text : 'Paused'}</div>
            </div>
            <div className="col end">
              {r.enabled && r.next_live_at && <span className="number small-number">{shortTime(r.next_live_at)}</span>}
              {r.enabled && r.next_live_at && <span className="small muted">{dayOf(r.next_live_at)}</span>}
            </div>
          </div>
        ))}
      </div>
      {creating && <RoutineEditor existing={null} part="all" onClose={() => setCreating(false)} onSaved={(r) => { setCreating(false); navigate(`/routines/${r.id}`) }} />}
    </div>
  )
}

type Part = 'all' | 'title' | 'schedule' | 'instructions' | 'agent'

export function RoutinePage({ id }: { id: string }) {
  const phone = usePhone()
  const summary = useStore((s) => s.routines.find((r) => r.id === id))
  const engines = useStore((s) => s.engines)
  const online = useStore((s) => s.connection.kind === 'online')
  const [full, setFull] = useState<Full | null>(null)
  const [editing, setEditing] = useState<Part | null>(null)
  const [notesOpen, setNotesOpen] = useState(false)
  const [menu, setMenu] = useState(false)
  const [skipMenu, setSkipMenu] = useState(false)
  useEffect(() => {
    let live = true
    store.api.call(`GET`, `/api/routines/${id}`).then((r) => live && setFull(r)).catch((e) => store.toast(`Loading the routine: ${e.message}`, { error: true }))
    return () => { live = false }
  }, [id, summary])
  const r: Full | undefined = full ?? summary
  if (!r) return <div className="center-empty muted">Loading…</div>
  const engine = engines.find((e) => e.id === r.engine)
  const cron = (r.triggers ?? []).filter((t) => t.kind !== 'once')
  const followUps = (r.triggers ?? []).filter((t) => t.kind === 'once')
  const options = orderedOptions(engine?.config_options ?? [])
  const picks = options.map((o) => nameOf(o, r.config?.[o.id] ?? o.current)).filter(Boolean)
  const call = (what: string, method: string, path: string, body?: unknown) =>
    store.routineCall(what, method, path, body).then((x) => { if (x && x.id === r.id) setFull((f) => ({ ...x, runs: f?.runs })) ; return x })
  const skip = (trigger: string | null, runs: number | null, today = false) => {
    setSkipMenu(false)
    void call('Skipping', 'POST', `/api/routines/${r.id}/skip`, { ...(trigger ? { trigger } : {}), ...(today ? { today: true } : { runs }) })
  }
  const remove = async () => {
    setMenu(false)
    if (!confirm(`Delete “${r.title}” and its run history? Its run chats stay as ordinary tasks.`)) return
    const ok = await store.routineCall('Deleting', 'DELETE', `/api/routines/${r.id}`)
    if (ok) navigate('/routines', phone)
  }
  const skipping = cron.reduce((n, t) => n + (t.skip_runs ?? 0), 0)

  return (
    <div className="page">
      <div className="page-inner">
        <div className="routine-head">
          {phone && <IconButton label="Back" onClick={() => goBack('/routines')}><ArrowLeft /></IconButton>}
          <CrewFace look={lookFor(r.engine, engines)} state={r.enabled ? 'idle' : 'asleep'} size={56} />
          <div className="grow col">
            <h1>{r.title}</h1>
            <span className="muted">{[engine?.name, r.enabled ? 'On' : 'Paused', r.version ? `version ${r.version}` : null].filter(Boolean).join(' · ')}</span>
          </div>
          <div className="head-actions">
          {r.session_id && <Button onClick={() => navigate(`/chat/${r.session_id}`)}><ChatsCircle /> Latest chat</Button>}
          <Button disabled={!online} onClick={() => call(r.enabled ? 'Pausing' : 'Resuming', 'PATCH', `/api/routines/${r.id}`, { enabled: !r.enabled })}>
            {r.enabled ? <><Pause /> Pause</> : <><Play /> Resume</>}
          </Button>
          <Button variant="primary" disabled={!online} onClick={() => store.runRoutine(r.id)}><Play weight="fill" /> Run now</Button>
          <Popover open={menu} onClose={() => setMenu(false)} placement="down-end"
            trigger={<IconButton label="More" active={menu} onClick={() => setMenu(!menu)}><DotsThree weight="bold" /></IconButton>}>
            <Menu>
              <MenuItem icon={<TextAa />} onClick={() => { setMenu(false); setEditing('title') }}>Rename</MenuItem>
              <MenuItem icon={<Trash />} danger onClick={remove}>Delete</MenuItem>
            </Menu>
          </Popover>
          </div>
        </div>

        <div className="section-row">
          <SectionTitle text="Schedule" />
          <Popover open={skipMenu} onClose={() => setSkipMenu(false)} placement="down-end"
            trigger={<Button variant="text" size="s" icon={<CalendarX />} disabled={!online || !r.enabled} onClick={() => setSkipMenu(!skipMenu)}>Skip…</Button>}>
            <Menu label="Skip firings; the routine carries on by itself after them" wide>
              {cron.length > 1 && <MenuItem hint="Every trigger" onClick={() => skip(null, 1)}>Skip the next run</MenuItem>}
              {cron.map((t) => <MenuItem key={t.name} hint={nextOf(r, t.name)} onClick={() => skip(t.name, (t.skip_runs ?? 0) + 1)}>Skip the next {cron.length > 1 ? `“${t.name}”` : 'run'}</MenuItem>)}
              <MenuItem hint="Every firing left today, and today's retries" onClick={() => skip(null, null, true)}>Skip the rest of today</MenuItem>
              {skipping > 0 && <MenuItem danger hint={`Skipping ${skipping} now`} onClick={() => skip(null, 0)}>Don't skip</MenuItem>}
            </Menu>
          </Popover>
          <IconButton size="s" label="Edit the schedule" disabled={!online} onClick={() => setEditing('schedule')}><PencilSimple /></IconButton>
        </div>
        <div className="card">
          {cron.map((t) => (
            <div key={t.id ?? t.name} className="trigger">
              <b>{t.name === 'main' && cron.length === 1 ? 'Runs' : t.name}</b>
              <span className="grow">{t.schedule_text ?? t.schedule}</span>
              {t.enabled === false && <span className="tag">off</span>}
              {(t.max_attempts ?? 1) > 1 && <span className="small muted">up to {t.max_attempts} tries</span>}
              {(t.skip_runs ?? 0) > 0 && t.enabled !== false && (
                <span className="chip skip-chip">Skip {t.skip_runs}
                  <IconButton size="xs" label="Don't skip" disabled={!online} onClick={() => skip(t.name, 0)}><X /></IconButton>
                </span>
              )}
            </div>
          ))}
          {followUps.map((f) => (
            <div key={f.id} className="trigger small">
              <span className="grow">Retry of {f.parent ?? f.name} at {dayOf(f.next_run_at ?? '')} {shortTime(f.next_run_at ?? '')} · attempt {f.attempt ?? 2} of {f.max_attempts}{f.reason ? ` · ${f.reason}` : ''}</span>
              <Button variant="text" size="s" disabled={!online} onClick={() => call('Cancelling the retry', 'DELETE', `/api/routines/${r.id}/later/${f.id}`).then(() => store.api.call('GET', `/api/routines/${r.id}`).then(setFull))}>Cancel</Button>
            </div>
          ))}
          {(r.upcoming ?? []).length > 0 && (
            <div className="upcoming">
              {r.upcoming!.slice(0, 6).map((u, i) => <span key={i} className={`chip${u.skipped ? ' skipped' : ''}`}>{dayOf(u.at)} {shortTime(u.at)}{u.trigger && u.trigger !== 'main' ? ` · ${u.trigger}` : ''}{u.skipped ? ' · skipped' : ''}</span>)}
            </div>
          )}
        </div>

        <div className="section-row">
          <SectionTitle text="Instructions" />
          <IconButton size="s" label="Edit the instructions" disabled={!online} onClick={() => setEditing('instructions')}><PencilSimple /></IconButton>
        </div>
        <div className="card"><Markdown text={r.instructions ?? ''} /></div>

        <div className="section-row">
          <SectionTitle text="Notes" />
          <IconButton size="s" label="Edit the notes" disabled={!online} onClick={() => setNotesOpen(true)}><PencilSimple /></IconButton>
        </div>
        <div className="card">{r.notes ? <Markdown text={r.notes} /> : <span className="muted">No notes. Runs add what a later run needs to know (where a button is, a trap).</span>}</div>

        <div className="section-row">
          <SectionTitle text="Agent" />
          <IconButton size="s" label="Edit the agent" disabled={!online} onClick={() => setEditing('agent')}><PencilSimple /></IconButton>
        </div>
        <div className="card col gap-s">
          <div className="row-center gap-s">
            <CrewFace look={lookFor(r.engine, engines)} state="idle" size={24} animate={false} />
            <b>{engine?.name ?? r.engine ?? 'Default agent'}</b>
            <span className="muted">{[...picks, r.auto_approve ? 'Auto-approve' : 'You OK each prompt'].join(' · ')}</span>
          </div>
          <ToggleRow title="Alarm if a run fails" hint="A failed run rings full screen on the phone until you tap Got it (not during Do Not Disturb)"
            checked={!!r.alarm_on_fail} disabled={!online} onChange={(v) => call('Changing the alarm', 'PATCH', `/api/routines/${r.id}`, { alarm_on_fail: v })} />
        </div>

        {(full?.runs?.length ?? 0) > 0 && (
          <>
            <SectionTitle text="Latest runs" />
            <div className="rows">
              {full!.runs!.slice(0, 8).map((run: any) => (
                <div key={run.id} className="task-row" onClick={() => run.session_id && navigate(`/chat/${run.session_id}`)}>
                  <span className={`run-status ${run.status}`}>{run.status}</span>
                  <div className="grow col min0">
                    <div className="small ellipsis">{run.summary || run.result_reason || (run.trigger === 'manual' ? 'Run now' : 'Scheduled run')}</div>
                  </div>
                  <span className="small muted">{shortAge(run.started_at ?? run.created_at)}</span>
                </div>
              ))}
            </div>
          </>
        )}
      </div>
      {editing && <RoutineEditor existing={r} part={editing} onClose={() => setEditing(null)} onSaved={(x) => { setEditing(null); setFull((f) => ({ ...x, runs: f?.runs })) }} />}
      {notesOpen && <NotesEditor routine={r} onClose={() => setNotesOpen(false)} onSaved={(x) => { setNotesOpen(false); setFull((f) => ({ ...x, runs: f?.runs })) }} />}
    </div>
  )
}

/** "Tue 09:55": the trigger's next firing that is not skipped. */
function nextOf(r: Routine, trigger: string): string | undefined {
  const u = (r.upcoming ?? []).find((x) => (x.trigger ?? 'main') === trigger && !x.skipped)
  return u ? `Next: ${dayOf(u.at)} ${shortTime(u.at)}` : undefined
}

const PRESETS: [string, string][] = [
  ['Weekdays 19:00', '0 19 * * 1-5'],
  ['Every day 09:00', '0 9 * * *'],
  ['Fridays 18:00', '0 18 * * 5'],
  ["Month's last day 19:00", '0 19 L * *'],
  ["Month's last weekday 18:00", '0 18 LW * *'],
  ['Every hour', '0 * * * *'],
]

interface Draft { key: number; name: string; schedule: string; attempts: number; enabled: boolean }
interface Preview { text?: string; next?: string[]; error?: string }
let draftKey = 1

/** One trigger in the editor: name, on/off, the cron schedule read back in words as you type, presets and tries. */
function TriggerDraft({ draft, timezone, duplicate, canRemove, onChange, onRemove, onValid }: {
  draft: Draft; timezone?: string | null; duplicate: boolean; canRemove: boolean
  onChange: (d: Draft) => void; onRemove: () => void; onValid: (ok: boolean) => void
}) {
  const [preview, setPreview] = useState<Preview | null>(null)
  const [presets, setPresets] = useState(false)
  useEffect(() => {
    let live = true
    setPreview(null)
    const t = setTimeout(async () => {
      try {
        const p = await store.api.call<any>('POST', '/api/routines/preview', { body: { schedule: draft.schedule.trim(), ...(timezone ? { timezone } : {}) }, retry: false })
        if (live) { setPreview({ text: p.schedule_text, next: p.next_runs }); onValid(true) }
      } catch (e: any) {
        if (live) { setPreview({ error: e.message }); onValid(false) }
      }
    }, 350)
    return () => { live = false; clearTimeout(t) }
  }, [draft.schedule, timezone]) // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <div className="trigger-draft">
      <div className="row-center gap-s">
        <TextField className="grow" label="Name" value={draft.name} maxLength={40} error={duplicate || !draft.name.trim()}
          hint={duplicate ? 'Two triggers have this name' : undefined} onChange={(v) => onChange({ ...draft, name: v })} />
        <Switch label="On" checked={draft.enabled} onChange={(v) => onChange({ ...draft, enabled: v })} />
        {canRemove && <IconButton label="Remove the trigger" onClick={onRemove}><Trash /></IconButton>}
      </div>
      <TextField label="minute hour day month weekday" mono value={draft.schedule} onChange={(v) => onChange({ ...draft, schedule: v })}
        error={!!preview?.error}
        aside={
          <Popover open={presets} onClose={() => setPresets(false)} placement="down-end"
            trigger={<Button variant="link" onClick={(e) => { e.preventDefault(); setPresets(!presets) }}>Presets</Button>}>
            <Menu>{PRESETS.map(([label, cron]) => <MenuItem key={cron} hint={cron} onClick={() => { setPresets(false); onChange({ ...draft, schedule: cron }) }}>{label}</MenuItem>)}</Menu>
          </Popover>
        }
        hint={!preview ? 'Checking…' : preview.error ?? `${preview.text}. Next: ${(preview.next ?? []).slice(0, 2).map((x) => `${dayOf(x)} ${shortTime(x)}`).join(' · ')}`} />
      <div className="row-center gap-s">
        <span className="grow small">Tries per firing</span>
        <Stepper label="Tries per firing" value={draft.attempts} min={1} max={10} onChange={(v) => onChange({ ...draft, attempts: v })} />
      </div>
    </div>
  )
}

/** Create a routine (every field), or edit one section of it ([part]): only that section is shown and saved. */
function RoutineEditor({ existing, part, onClose, onSaved }: { existing: Routine | null; part: Part; onClose: () => void; onSaved: (r: Routine) => void }) {
  const engines = useStore((s) => s.engines)
  const prefs = useStore((s) => s.prefs)
  const all = part === 'all' || !existing
  const show = { title: all || part === 'title', schedule: all || part === 'schedule', instructions: all || part === 'instructions', agent: all || part === 'agent' }
  const [title, setTitle] = useState(existing?.title ?? '')
  const [drafts, setDrafts] = useState<Draft[]>(() => {
    const start = (existing?.triggers ?? []).filter((t) => t.kind !== 'once')
    return start.length
      ? start.map((t: RoutineTrigger) => ({ key: draftKey++, name: t.name, schedule: t.schedule ?? '', attempts: t.max_attempts ?? 1, enabled: t.enabled !== false }))
      : [{ key: draftKey++, name: 'main', schedule: '0 19 * * 1-5', attempts: 1, enabled: true }]
  })
  const [bad, setBad] = useState<Record<number, boolean>>({})
  const [instructions, setInstructions] = useState(existing?.instructions ?? '')
  const [engineId, setEngineId] = useState<string | null>(existing?.engine ?? prefs.last_engine ?? engines[0]?.id ?? null)
  const engine = engines.find((e) => e.id === engineId)
  const options: ConfigOption[] = useMemo(() => orderedOptions(engine?.config_options ?? []), [engine])
  const defaults = (id: string | null): Record<string, string> =>
    existing && id === existing.engine ? existing.config ?? {} : (id ? prefs[`engine.${id}`]?.config ?? {} : {})
  const [picks, setPicks] = useState<Record<string, string>>(() => defaults(engineId))
  const [autoApprove, setAutoApprove] = useState(existing?.auto_approve ?? false)
  const [note, setNote] = useState('')
  const [saving, setSaving] = useState(false)

  const names = drafts.map((d) => d.name.trim().toLowerCase())
  const scheduleOk = drafts.length > 0 && drafts.every((d) => d.schedule.trim() && d.name.trim() && !bad[d.key]) && new Set(names).size === names.length
  const valid = (!show.title || !!title.trim()) && (!show.instructions || !!instructions.trim()) && (!show.schedule || scheduleOk) && !saving

  const save = async () => {
    if (!valid) return
    setSaving(true)
    const fields: Record<string, unknown> = {}
    if (show.title) fields.title = title.trim()
    if (show.schedule) fields.triggers = drafts.map((d) => ({ name: d.name.trim().toLowerCase(), schedule: d.schedule.trim(), max_attempts: d.attempts, enabled: d.enabled }))
    if (show.instructions) fields.instructions = instructions.trim()
    if (show.agent) {
      fields.auto_approve = autoApprove
      if (engineId) fields.engine = engineId
      fields.config = Object.fromEntries(Object.entries(picks).filter(([k, v]) => options.some((o) => o.id === k && o.options?.some((c) => c.value === v))))
    }
    if (existing && note.trim()) fields.note = note.trim()
    const r = existing
      ? await store.routineCall('Saving the routine', 'PATCH', `/api/routines/${existing.id}`, fields)
      : await store.routineCall('Creating the routine', 'POST', '/api/routines', fields)
    setSaving(false)
    if (r) onSaved(r)
  }
  const heading = !existing ? 'New routine' : ({ title: 'Rename', schedule: 'Schedule', instructions: 'Instructions', agent: 'Agent', all: 'Edit routine' } as const)[part]

  return (
    <Dialog title={heading} className="routine-editor" onClose={onClose}
      actions={<Button variant="primary" size="s" disabled={!valid} onClick={save}>{saving ? 'Saving…' : 'Save'}</Button>}>
      <form className="col gap-m" onSubmit={(e) => { e.preventDefault(); void save() }}>
        {show.title && <TextField label="Title" value={title} maxLength={200} autoFocus={part === 'title'} onChange={setTitle} />}
        {show.schedule && (
          <>
            <div className="sheet-label">Triggers: when it runs</div>
            {drafts.map((d, i) => (
              <TriggerDraft key={d.key} draft={d} timezone={existing?.timezone} canRemove={drafts.length > 1}
                duplicate={names.filter((n) => n === d.name.trim().toLowerCase()).length > 1}
                onChange={(x) => setDrafts((all) => all.map((y, j) => (j === i ? x : y)))}
                onRemove={() => setDrafts((all) => all.filter((_, j) => j !== i))}
                onValid={(ok) => setBad((b) => ({ ...b, [d.key]: !ok }))} />
            ))}
            {drafts.length < 10 && (
              <Button variant="text" icon={<Plus />} onClick={() => setDrafts((all) => [...all, {
                key: draftKey++, name: all.length === 1 && all[0].name === 'main' ? 'second' : `trigger ${all.length + 1}`, schedule: '0 9 * * 1-5', attempts: 1, enabled: true,
              }])}>Add trigger</Button>
            )}
            <p className="fine">Several triggers make one routine with one chat (a morning scan and an evening report). Each run is told which trigger fired, today's date and the month's last day; write a part per trigger in the instructions. More than 1 try lets a run ask Krewd to retry later (“the build is still running”), never more than that.</p>
          </>
        )}
        {show.instructions && (
          <TextField label="Instructions" rows={all ? 6 : 14} value={instructions} maxLength={20000} autoFocus={part === 'instructions'} onChange={setInstructions}
            placeholder="What should Krewd do on each run? Say what needs your review before it submits anything." />
        )}
        {existing && (show.schedule || show.instructions) && (
          <TextField label="What changed (optional, kept with the version)" value={note} maxLength={500} onChange={setNote} />
        )}
        {show.agent && (
          <>
            <div className="sheet-label">Who</div>
            <CrewPicker engines={engines} selected={engineId} onPick={(e) => { setEngineId(e); setPicks(defaults(e)) }} />
            {existing && engineId !== existing.engine && (
              <p className="fine accent">The routine's chat moves to this agent, which reads what was done there from Krewd. Switching back later resumes the first agent's own session.</p>
            )}
            {options.length === 0 && <p className="fine">{engine?.name ?? 'This agent'} has not listed its settings yet. They appear here once it has started.</p>}
            <AgentOptions options={options} selected={(o) => picks[o.id] ?? o.current} onPick={(o, v) => setPicks((p) => ({ ...p, [o.id]: v }))}
              autoApprove={autoApprove} onAutoApprove={setAutoApprove} />
            <p className="fine">{autoApprove ? 'During runs, agent prompts are answered for you.' : 'During runs, you OK each agent prompt (the run waits for you).'}</p>
          </>
        )}
      </form>
    </Dialog>
  )
}

function NotesEditor({ routine, onClose, onSaved }: { routine: Routine; onClose: () => void; onSaved: (r: Routine) => void }) {
  const [text, setText] = useState(routine.notes ?? '')
  const [saving, setSaving] = useState(false)
  const save = async () => {
    setSaving(true)
    const r = await store.routineCall('Saving the notes', 'PUT', `/api/routines/${routine.id}/notes`, { notes: text.trim(), by: 'owner' })
    setSaving(false)
    if (r) onSaved(r)
  }
  return (
    <Dialog title="Notes" className="routine-editor" onClose={onClose}
      actions={<Button variant="primary" size="s" disabled={saving || text.length > 8000} onClick={save}>{saving ? 'Saving…' : 'Save'}</Button>}>
      <div className="col gap-m">
        <p className="fine">Each run reads these: keep only what a later run needs (where a button is, an entry's exact name, a trap). Every change keeps the earlier text.</p>
        <TextField rows={14} value={text} maxLength={8000} autoFocus onChange={setText} hint={`${text.length} / 8000`} />
      </div>
    </Dialog>
  )
}
