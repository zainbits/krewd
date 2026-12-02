/**
 * Routines (the app's RoutinesScreen.kt), first version: the list with what runs next, and a routine's overview
 * (schedule, what comes next, instructions, notes, latest runs) with Run now, Pause/Resume and its chat. Editing comes
 * in the next version; ask an agent or use the phone meanwhile.
 */
import { useEffect, useState } from 'react'
import { Play, Pause, ChatsCircle } from '@phosphor-icons/react'
import type { Routine } from '../lib/models'
import { store, useStore } from '../lib/store'
import { dayOf, shortAge, shortTime } from '../lib/format'
import { CrewFace, lookFor } from './CrewFace'
import { Markdown } from './Markdown'
import { navigate } from './nav'
import { SectionTitle } from './Home'
import { Button } from './kit'

export function RoutineList({ open }: { open: string | null }) {
  const routines = useStore((s) => s.routines)
  const engines = useStore((s) => s.engines)
  return (
    <div className="home">
      <header className="home-head"><span className="wordmark small">Routines</span></header>
      {routines.length === 0 && <p className="muted empty">No routines yet. Ask an agent to set one up ("every weekday at 9:55, check in on ...").</p>}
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
    </div>
  )
}

export function RoutinePage({ id }: { id: string }) {
  const summary = useStore((s) => s.routines.find((r) => r.id === id))
  const engines = useStore((s) => s.engines)
  const [full, setFull] = useState<(Routine & { runs?: any[] }) | null>(null)
  useEffect(() => {
    let live = true
    store.api.call(`GET`, `/api/routines/${id}`).then((r) => live && setFull(r)).catch((e) => store.toast(`Loading the routine: ${e.message}`, { error: true }))
    return () => { live = false }
  }, [id, summary])
  const r = full ?? summary
  if (!r) return <div className="center-empty muted">Loading…</div>
  const engine = engines.find((e) => e.id === r.engine)
  return (
    <div className="page">
      <div className="page-inner">
        <div className="routine-head">
          <CrewFace look={lookFor(r.engine, engines)} state={r.enabled ? 'idle' : 'asleep'} size={56} />
          <div className="grow col">
            <h1>{r.title}</h1>
            <span className="muted">{[engine?.name, r.enabled ? 'On' : 'Paused'].filter(Boolean).join(' · ')}</span>
          </div>
          {r.session_id && <Button onClick={() => navigate(`/chat/${r.session_id}`)}><ChatsCircle /> Latest chat</Button>}
          <Button onClick={() => store.api.call('PATCH', `/api/routines/${r.id}`, { body: { enabled: !r.enabled } }).catch((e) => store.toast(e.message, { error: true }))}>
            {r.enabled ? <><Pause /> Pause</> : <><Play /> Resume</>}
          </Button>
          <Button variant="primary" onClick={() => store.runRoutine(r.id)}><Play weight="fill" /> Run now</Button>
        </div>
        <SectionTitle text="Schedule" />
        <div className="card">
          {(r.triggers ?? []).filter((t) => t.kind !== 'once').map((t) => (
            <div key={t.id ?? t.name} className="trigger"><b>{t.name === 'main' ? 'Runs' : t.name}</b> <span>{t.schedule_text ?? t.schedule}</span>{t.enabled === false && <span className="tag">off</span>}</div>
          ))}
          {(r.upcoming ?? []).length > 0 && (
            <div className="upcoming">
              {r.upcoming!.slice(0, 5).map((u, i) => <span key={i} className={`chip${u.skipped ? ' skipped' : ''}`}>{dayOf(u.at)} {shortTime(u.at)}{u.trigger && u.trigger !== 'main' ? ` · ${u.trigger}` : ''}{u.skipped ? ' · skipped' : ''}</span>)}
            </div>
          )}
        </div>
        <SectionTitle text="Instructions" />
        <div className="card"><Markdown text={r.instructions ?? ''} /></div>
        {r.notes && <><SectionTitle text="Notes" /><div className="card"><Markdown text={r.notes} /></div></>}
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
        <p className="fine">Changing the schedule or instructions comes to the web in the next version; ask an agent ("change routine X to ...") or use the phone.</p>
      </div>
    </div>
  )
}
