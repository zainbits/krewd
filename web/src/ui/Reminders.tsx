/**
 * Reminders (the app's Reminders.kt), at the top of the Routines list: a text and a time, fired once. Krewd notifies
 * at once with the text (a Needs you card); with Agent on, an agent in its own chat follows up, made useful with the
 * memory, the attached chats and the instructions (Krewd's default prefilled, editable). New reminder and a click on
 * a pending one open the editor; a fired one opens its result (the agent's answer, its chat, Run agent).
 */
import { useEffect, useState } from 'react'
import { Bell, BellSimpleRinging, ChatsCircle, Play, Plus, Trash, X } from '@phosphor-icons/react'
import type { Reminder } from '../lib/models'
import { store, useStore } from '../lib/store'
import { dayOf, dueText, shortTime } from '../lib/format'
import { CrewPicker } from './AgentOptions'
import { Markdown } from './Markdown'
import { navigate } from './nav'
import { SectionTitle } from './Home'
import { Button, Chip, Dialog, Menu, MenuItem, Popover, TextField, ToggleRow } from './kit'

/** The template's default instructions, loaded once from the server. */
let template: { instructions: string } | null = null

const pad = (n: number) => String(n).padStart(2, '0')
/** An ISO time as the value of a datetime-local input (this browser's local time). */
const localInput = (iso: string) => {
  const d = new Date(iso)
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}
const tomorrowNine = () => {
  const d = new Date()
  d.setDate(d.getDate() + 1)
  d.setHours(9, 0, 0, 0)
  return d.toISOString()
}

export function reminderState(r: Reminder): string {
  if (r.status === 'pending') return `${dayOf(r.due_at)} ${shortTime(r.due_at)}${r.agent ? '' : ' · no agent'}`
  const agent = ({
    queued: 'agent starting', running: 'agent working', done: 'agent answered', error: 'agent stopped',
    cancelled: 'agent stopped', expired: 'agent not run (over 6 h late)',
  } as Record<string, string>)[r.agent_status ?? ''] ?? null
  return [`Reminded ${dayOf(r.fired_at)} ${shortTime(r.fired_at)}`, r.late ? 'late' : null, agent].filter(Boolean).join(' · ')
}

export function ReminderSection() {
  const reminders = useStore((s) => s.reminders)
  const [open, setOpen] = useState<Reminder | 'new' | null>(null)
  const current = open && open !== 'new' ? reminders.find((r) => r.id === open.id) ?? null : null
  const done = reminders.filter((r) => r.status === 'fired' && r.agent_status !== 'queued' && r.agent_status !== 'running').length
  return (
    <>
      <div className="section-row">
        <SectionTitle text="Reminders" count={reminders.filter((r) => r.status === 'pending').length || undefined} />
        {/* Fired reminders are only history (their chats stay), so one click forgets them all. */}
        {done > 0 && <Button variant="text" size="s" onClick={() => void store.request('Clearing done reminders', 'POST', '/api/reminders/clear')}>Clear {done} done</Button>}
        <Button variant="text" size="s" icon={<Plus />} onClick={() => setOpen('new')}>New reminder</Button>
      </div>
      {reminders.length === 0 && <p className="muted empty">No reminders. Add one, or tell an agent “remind me tomorrow at 10 to …”.</p>}
      <div className="rows">
        {reminders.map((r) => (
          <div key={r.id} className={`task-row${r.status === 'fired' ? ' paused' : ''}`} onClick={() => setOpen(r)} role="button" tabIndex={0}>
            {r.status === 'pending' ? <Bell size={22} /> : <BellSimpleRinging size={22} />}
            <div className="grow col min0">
              <div className="row-title"><span className="ellipsis">{r.text}</span></div>
              <div className="small preview ellipsis">{reminderState(r)}</div>
            </div>
            {r.status === 'pending' && <span className="small muted">{dueText(r.due_at)}</span>}
          </div>
        ))}
      </div>
      {open === 'new' && <ReminderEditor existing={null} onClose={() => setOpen(null)} />}
      {current && current.status === 'pending' && <ReminderEditor existing={current} onClose={() => setOpen(null)} />}
      {current && current.status === 'fired' && <ReminderResult reminder={current} onClose={() => setOpen(null)} />}
    </>
  )
}

function ReminderEditor({ existing, onClose }: { existing: Reminder | null; onClose: () => void }) {
  const engines = useStore((s) => s.engines)
  const sessions = useStore((s) => s.sessions)
  const prefs = useStore((s) => s.prefs)
  const [text, setText] = useState(existing?.text ?? '')
  const [when, setWhen] = useState(localInput(existing?.due_at ?? tomorrowNine()))
  const [agent, setAgent] = useState(existing?.agent ?? true)
  const [instructions, setInstructions] = useState(existing?.instructions ?? template?.instructions ?? '')
  const [chats, setChats] = useState<{ id: string; title?: string }[]>(existing?.chats ?? [])
  const [engineId, setEngineId] = useState<string | null>(existing?.engine ?? prefs.last_engine ?? engines[0]?.id ?? null)
  const [picking, setPicking] = useState(false)
  const [saving, setSaving] = useState(false)
  useEffect(() => {
    if (existing || template) return
    let live = true
    store.api.call<{ instructions: string }>('GET', '/api/reminders/template')
      .then((t) => { template = t; if (live) setInstructions((v) => v || t.instructions) })
      .catch((e) => store.toast(`Loading the default instructions: ${e.message}`, { error: true }))
    return () => { live = false }
  }, [existing])
  const due = when ? new Date(when) : null
  const future = !!due && !Number.isNaN(due.getTime()) && due.getTime() > Date.now() - 60_000
  const valid = !!text.trim() && future && !saving

  const save = async () => {
    if (!valid || !due) return
    setSaving(true)
    const body: Record<string, unknown> = {
      text: text.trim(), due_at: due.toISOString(), agent, instructions: instructions.trim(), chats: chats.map((c) => c.id),
    }
    if (engineId) body.engine = engineId
    const r = existing
      ? await store.reminderCall('Saving the reminder', 'PATCH', `/api/reminders/${existing.id}`, body)
      : await store.reminderCall('Setting the reminder', 'POST', '/api/reminders', body)
    setSaving(false)
    if (r) onClose()
  }
  const remove = async () => {
    if (!existing || !confirm('Delete this reminder?')) return
    const ok = await store.request('Deleting the reminder', 'DELETE', `/api/reminders/${existing.id}`)
    if (ok) onClose()
  }
  const pickable = sessions.filter((s) => !s.manager && !chats.some((c) => c.id === s.id)).slice(0, 30)

  return (
    <Dialog title={existing ? 'Reminder' : 'New reminder'} className="routine-editor" onClose={onClose}
      actions={<>
        {existing && <Button variant="text" size="s" icon={<Trash />} onClick={remove}>Delete</Button>}
        <Button variant="primary" size="s" disabled={!valid} onClick={save}>{saving ? 'Saving…' : existing ? 'Save' : 'Set reminder'}</Button>
      </>}>
      <form className="col gap-m" onSubmit={(e) => { e.preventDefault(); void save() }}>
        <TextField label="Remind me to" rows={2} value={text} maxLength={2000} autoFocus onChange={setText}
          placeholder="Call the landlord about the deposit" />
        <TextField label="When" type="datetime-local" value={when} onChange={setWhen} error={!!when && !future}
          hint={!future ? 'Pick a time in the future' : `${dayOf(due!.toISOString())} at ${shortTime(due!.toISOString())}, ${dueText(due!.toISOString())}`} />
        <ToggleRow title="Agent" checked={agent} onChange={setAgent}
          hint={agent ? 'When it fires, an agent follows up in its own chat and makes the reminder useful.' : 'A plain reminder: only the notification.'} />
        {agent && (
          <>
            <TextField label="Instructions for the agent" rows={4} value={instructions} maxLength={8000} onChange={setInstructions}
              aside={template && instructions !== template.instructions
                ? <Button variant="link" onClick={(e) => { e.preventDefault(); setInstructions(template!.instructions) }}>Default</Button> : undefined}
              hint="Krewd tells the agent it is a reminder, when and where you set it. Replace this with what it should do." />
            <div className="field-label"><span className="grow">Chats it can read</span></div>
            <div className="row-center gap-s" style={{ flexWrap: 'wrap' }}>
              {chats.map((c) => (
                <Chip key={c.id} icon={<ChatsCircle />} onRemove={() => setChats((all) => all.filter((x) => x.id !== c.id))}>{c.title || 'Untitled'}</Chip>
              ))}
              {chats.length < 10 && (
                <Popover open={picking} onClose={() => setPicking(false)} placement="down-start"
                  trigger={<Button variant="text" size="s" icon={<Plus />} onClick={(e) => { e.preventDefault(); setPicking(!picking) }}>Attach chat</Button>}>
                  <Menu label="Recent chats">
                    {pickable.map((s) => (
                      <MenuItem key={s.id} onClick={() => { setPicking(false); setChats((all) => [...all, { id: s.id, title: s.title }]) }}>{s.title || 'Untitled'}</MenuItem>
                    ))}
                  </Menu>
                </Popover>
              )}
            </div>
            <div className="sheet-label">Who</div>
            <CrewPicker engines={engines} selected={engineId} onPick={setEngineId} />
          </>
        )}
      </form>
    </Dialog>
  )
}

function ReminderResult({ reminder: r, onClose }: { reminder: Reminder; onClose: () => void }) {
  const online = useStore((s) => s.connection.kind === 'online')
  const busy = r.agent_status === 'queued' || r.agent_status === 'running'
  const run = () => store.reminderCall('Starting the agent', 'POST', `/api/reminders/${r.id}/run`)
  const remove = async () => {
    const ok = await store.request('Deleting the reminder', 'DELETE', `/api/reminders/${r.id}`)
    if (ok) onClose()
  }
  return (
    <Dialog title="Reminder" className="routine-editor" onClose={onClose}
      actions={<>
        <Button variant="text" size="s" icon={<X />} onClick={remove}>Delete</Button>
        {r.session_id && <Button size="s" icon={<ChatsCircle />} onClick={() => { onClose(); navigate(`/chat/${r.session_id}`) }}>Open chat</Button>}
        <Button variant="primary" size="s" icon={<Play />} disabled={!online || busy} onClick={run}>{r.agent_status ? 'Run agent again' : 'Run agent'}</Button>
      </>}>
      <div className="col gap-m">
        <div className="card"><Markdown text={r.text} /></div>
        <p className="small muted">{reminderState(r)}</p>
        {r.agent_status === 'expired' && <p className="fine accent">Krewd was not running at its time, so the agent did not start by itself. Run it now if you still want it.</p>}
        {r.summary && <div className="card"><Markdown text={r.summary} /></div>}
      </div>
    </Dialog>
  )
}
