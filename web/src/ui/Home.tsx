/**
 * The Krewd tab's list (the app's TasksScreen.kt), as the desktop's second column: what needs you first, then what is
 * running with what each agent is doing, what runs next, and the rest of the chats.
 */
import { useEffect, useMemo, useRef, useState } from 'react'
import { Archive, EnvelopeSimple, MagnifyingGlass, PushPin, PushPinSlash, Trash, Stop, X, CalendarBlank, CaretDown, CaretRight, Folder } from '@phosphor-icons/react'
import type { Session } from '../lib/models'
import { isBusy, needSnoozed, sideLabel, sortNeeds } from '../lib/models'
import { store, useStore, type LiveInfo } from '../lib/store'
import { dayOf, elapsed, isToday, plainPreview, shortAge, shortTime, capitalize } from '../lib/format'
import { findChats } from '../lib/search'
import { ApprovalCard, AskCard, NeedCard, ProposalCard, SecretCard } from './Cards'
import { CrewFace, FACE_LABEL, faceOf, faceOfEngine, lookFor } from './CrewFace'
import { navigate } from './nav'
import { askWith, reviewProposal } from './NewTask'
import { ConnectionPill } from './Rail'
import { ActionSheet, Button, IconButton, MenuItem, useLongPress } from './kit'
import { usePhone } from '../lib/device'
import { canHaveProject, homeGroups, projectOf } from '../lib/projects'
import { WaitCard } from './Waits'
import { PinnedRow, ProjectRow, ProjectTag, openProjects } from './Projects'

export function useNow(ms: number) {
  const [now, setNow] = useState(Date.now())
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), ms)
    return () => clearInterval(t)
  }, [ms])
  return now
}

export function Home({ openChat }: { openChat: string | null }) {
  const phone = usePhone()
  // The search: null while it is only the icon in the header.
  const [find, setFind] = useState<string | null>(null)
  return (
    <div className="home">
      {find !== null ? <header className="home-head finding"><FindField q={find} onChange={setFind} onClose={() => setFind(null)} /></header> : (
        <header className="home-head">
          <span className="wordmark small">Krewd</span>
          <span className="grow" />
          <ConnectionPill />
          <IconButton label="Search chats" size={phone ? 'm' : 's'} onClick={() => setFind('')}><MagnifyingGlass /></IconButton>
        </header>
      )}
      {find?.trim() ? <Found q={find} openChat={openChat} /> : <Overview openChat={openChat} />}
    </div>
  )
}

function Overview({ openChat }: { openChat: string | null }) {
  const phone = usePhone()
  const sessions = useStore((s) => s.sessions)
  const approvals = useStore((s) => s.approvals)
  const needs = useStore((s) => s.needs)
  const proposals = useStore((s) => s.proposals)
  const secrets = useStore((s) => s.secrets)
  const asks = useStore((s) => s.asks)
  const routines = useStore((s) => s.routines)
  const waits = useStore((s) => s.waits)
  const engines = useStore((s) => s.engines)
  const live = useStore((s) => s.live)
  const projects = useStore((s) => s.projects)
  const now = useNow(30_000)
  const [showEarlier, setShowEarlier] = useState(false)
  const archivedCount = useStore((s) => s.archived?.length ?? 0)
  const [showSnoozed, setShowSnoozed] = useState(false)

  const v = useMemo(() => {
    const pending = approvals.filter((a) => a.status === 'pending')
    const sorted = sortNeeds(needs)
    return {
      pending,
      ...homeGroups(sessions, new Set(pending.map((a) => a.session_id)), projects, isToday),
      cards: sorted.filter((n) => !needSnoozed(n, now)),
      snoozed: sorted.filter((n) => needSnoozed(n, now)),
      upcoming: routines.filter((r) => r.enabled && r.next_live_at).sort((a, b) => Date.parse(a.next_live_at!) - Date.parse(b.next_live_at!)).slice(0, 4),
    }
  }, [sessions, approvals, needs, routines, projects, now])

  const needCount = v.pending.length + secrets.length + asks.length + proposals.length + v.cards.length
  const next = v.upcoming[0]
  const row = (s: Session) => <TaskRow key={s.id} s={s} open={s.id === openChat} />
  const sub = [
    needCount > 0 && v.working.length > 0 ? `${v.working.length} working` : null,
    needCount === 0 && v.working.length > 0 ? 'Nothing needs you' : null,
    needCount === 0 && v.working.length === 0 && waits.length === 0 ? 'Nothing running' : null,
    waits.length > 0 ? `${waits.length} waiting` : null,
    v.snoozed.length > 0 ? `${v.snoozed.length} snoozed` : null,
    next ? `${capitalize(next.title.toLowerCase())} at ${shortTime(next.next_live_at)}` : null,
  ].filter(Boolean).join(' · ')

  return (
    <>
      <div className="hero">
        <h1>
          {needCount > 0 ? <><span className="needs-ink">{needCount}</span> need you</> : v.working.length > 0 ? <><span className="primary-ink">{v.working.length}</span> working</> : 'All clear'}
        </h1>
        {sub && <p className="muted">{sub}</p>}
      </div>
      {engines.length > 0 && (
        <div className="roster">
          {engines.map((e) => {
            const face = faceOfEngine(e.id, sessions, live)
            // How many of this agent's chats are working (or waiting on you): one agent can work in several at once.
            const mine = sessions.filter((s) => s.engine === e.id && !s.archived)
            const n = mine.filter((s) => isBusy(s) || v.pending.some((a) => a.session_id === s.id)).length
            return (
              <button key={e.id} className="member" onClick={() => askWith(e.id)} title={`Give ${e.name} a task`}>
                <span className="face-wrap">
                  <CrewFace look={lookFor(e.id, engines)} state={face} size={54} label={`${e.name}, ${FACE_LABEL[face]}`} />
                  {n > 0 && <span className={`badge${face === 'needs' ? '' : ' working'}`} title={`${n} ${n === 1 ? 'chat' : 'chats'} working`}>{n}</span>}
                </span>
                <span className="title-s ellipsis">{e.name}</span>
                <span className={`small ${face === 'needs' ? 'needs-ink' : 'muted'}`}>{e.problem ? 'Not ready' : FACE_LABEL[face]}</span>
              </button>
            )
          })}
        </div>
      )}

      {(needCount > 0 || v.snoozed.length > 0) && <SectionTitle text="Needs you" count={needCount} />}
      <div className="group">
        {v.cards.map((n) => <NeedCard key={n.id} item={n} now={now} />)}
        {proposals.map((p) => <ProposalCard key={p.id} proposal={p} engines={engines} sessions={sessions} onReview={() => reviewProposal(p)} />)}
        {secrets.map((a) => <SecretCard key={a.id} ask={a} session={sessions.find((s) => s.id === a.session_id)} engines={engines} />)}
        {asks.map((a) => <AskCard key={a.id} ask={a} session={sessions.find((s) => s.id === a.session_id)} engines={engines} />)}
        {v.pending.map((a) => <ApprovalCard key={a.id} approval={a} session={sessions.find((s) => s.id === a.session_id)} engines={engines} />)}
      </div>
      {v.snoozed.length > 0 && (
        <>
          <button className="fold" onClick={() => setShowSnoozed(!showSnoozed)}>{showSnoozed ? <CaretDown /> : <CaretRight />} Snoozed ({v.snoozed.length})</button>
          {showSnoozed && <div className="group">{v.snoozed.map((n) => <NeedCard key={n.id} item={n} now={now} snoozed />)}</div>}
        </>
      )}

      {v.working.length > 0 && (
        <>
          <SectionTitle text="Working" count={v.working.length} />
          <div className="group">{v.working.map((s) => <WorkingCard key={s.id} session={s} live={live[s.id]} open={s.id === openChat} project />)}</div>
        </>
      )}

      {waits.length > 0 && (
        <>
          <SectionTitle text="Waiting" count={waits.length} />
          <div className="group">{waits.map((w) => <WaitCard key={w.id} wait={w} open={w.session_id === openChat} />)}</div>
        </>
      )}

      {v.upcoming.length > 0 && (
        <>
          <SectionTitle text="Coming up" />
          <div className="coming-up">
            {v.upcoming.map((r) => (
              <button key={r.id} className="soon" onClick={() => navigate(`/routines/${r.id}`)}>
                <span className="number">{shortTime(r.next_live_at)}</span>
                <span className="ellipsis">{r.title}</span>
                <span className="muted small">{[engines.find((e) => e.id === r.engine)?.name, dayOf(r.next_live_at)].filter(Boolean).join(' · ')}</span>
              </button>
            ))}
          </div>
        </>
      )}

      {sessions.length === 0 && <p className="muted empty">No tasks yet. {phone ? 'Tap an agent to give it one' : 'Write one in the middle'}: it runs on your server with its terminal and browser.</p>}
      {v.unread.length > 0 && <><SectionTitle text="Unread" count={v.unread.length} /><div className="rows">{v.unread.map((s) => <TaskRow key={s.id} s={s} open={s.id === openChat} project />)}</div></>}
      {(v.pinned.length > 0 || v.projects.length > 0) && (
        <div className="rows projects">
          {v.pinned.length > 0 && <PinnedRow chats={v.pinned} row={row} />}
          {v.projects.map((p) => <ProjectRow key={p.id} project={p} row={row} />)}
        </div>
      )}
      {v.today.length > 0 && <><SectionTitle text="Today" /><div className="rows">{v.today.map((s) => <TaskRow key={s.id} s={s} open={s.id === openChat} />)}</div></>}
      {v.earlier.length > 0 && (showEarlier ? (
        <><SectionTitle text="Earlier" count={v.earlier.length} /><div className="rows">{v.earlier.map((s) => <TaskRow key={s.id} s={s} open={s.id === openChat} />)}</div></>
      ) : (
        <Button variant="text" className="center" onClick={() => setShowEarlier(true)}>{v.earlier.length === 1 ? '1 earlier task' : `${v.earlier.length} earlier tasks`}</Button>
      ))}
      {archivedCount > 0 && <Button variant="text" className="center" onClick={() => navigate('/settings/chats')}>Archived ({archivedCount})</Button>}
    </>
  )
}

/** The header's search icon, opened into a field over the whole header. Leaving it empty closes it. */
function FindField({ q, onChange, onClose }: { q: string; onChange: (q: string) => void; onClose: () => void }) {
  const input = useRef<HTMLInputElement>(null)
  useEffect(() => input.current?.focus(), [])
  return (
    <div className="home-find" role="search">
      <MagnifyingGlass />
      <input
        ref={input} value={q} placeholder="Search chats" aria-label="Search chats" enterKeyHint="search" autoComplete="off" spellCheck={false}
        onChange={(e) => onChange(e.target.value)}
        onBlur={() => { if (!q.trim()) onClose() }}
        onKeyDown={(e) => {
          if (e.key === 'Escape') { e.preventDefault(); onClose() }
          if (e.key === 'Enter' && !e.nativeEvent.isComposing) e.currentTarget.blur()
        }}
      />
      <IconButton label="Close search" onMouseDown={(e) => e.preventDefault()} onClick={onClose}><X /></IconButton>
    </div>
  )
}

/** What the search finds: the chats, then the archived ones. */
function Found({ q, openChat }: { q: string; openChat: string | null }) {
  const sessions = useStore((s) => s.sessions)
  const archived = useStore((s) => s.archived)
  const live = useStore((s) => s.live)
  const chats = useMemo(() => findChats(q, sessions.filter((s) => !s.archived)), [q, sessions])
  const old = useMemo(() => findChats(q, archived ?? []), [q, archived])
  return (
    <>
      {chats.length > 0 && <><SectionTitle text="Chats" count={chats.length} /><div className="rows">{chats.map((s) => isBusy(s)
        ? <WorkingCard key={s.id} session={s} live={live[s.id]} open={s.id === openChat} /> : <TaskRow key={s.id} s={s} open={s.id === openChat} />)}</div></>}
      {old.length > 0 && <><SectionTitle text="Archived" count={old.length} /><div className="rows">{old.map((s) => <TaskRow key={s.id} s={s} open={s.id === openChat} />)}</div></>}
      {chats.length + old.length === 0 && <p className="muted empty">No chat has “{q.trim()}” in its title or latest message.</p>}
    </>
  )
}

export function SectionTitle({ text, count }: { text: string; count?: number }) {
  return (
    <h2 className="section-title">
      <span className="grow">{text}</span>
      {count !== undefined && <span className="count">{count}</span>}
    </h2>
  )
}

function Elapsed({ since }: { since: number }) {
  const now = useNow(1000)
  return <span className="mono">{elapsed(since, now)}</span>
}

function WorkingCard({ session, live, open, project }: { session: Session; live?: LiveInfo; open: boolean; project?: boolean }) {
  const engines = useStore((s) => s.engines)
  const engine = engines.find((e) => e.id === session.engine)
  const face = faceOf(session, live)
  const side = sideLabel(session)
  const [held, setHeld] = useState(false)
  const hold = useLongPress(() => setHeld(true))
  return (
    <>
    {held && <ChatSheet s={session} onClose={() => setHeld(false)} working />}
    <div className={`card working-card${open ? ' open' : ''}`} data-chat={session.id} onClick={() => navigate(`/chat/${session.id}`)} {...hold}>
      <div className="grow col min0">
        <div className="card-head">
          <CrewFace look={lookFor(session.engine, engines)} state={face} size={22} />
          <span className="primary-ink ellipsis">{live?.activity ?? 'Working'}</span>
        </div>
        <div className="title-m two-lines">{session.pinned && <PushPin weight="fill" className="primary-ink inline-icon" />}{session.title}{side && <span className="tag">{side}</span>}</div>
        <div className="muted small meta">
          <span>{engine?.name ?? session.engine}</span>
          {live && <><span>·</span><Elapsed since={live.since} />{live.steps > 0 && <><span>·</span><span>{live.steps === 1 ? '1 step' : `${live.steps} steps`}</span></>}</>}
          {project && <ProjectTag s={session} dot />}
        </div>
      </div>
      {session.browser_tab?.id && <TabStill tabId={session.browser_tab.id} url={session.browser_tab.url} />}
      <div className="row-actions" onClick={(e) => e.stopPropagation()}>
        <ProjectButton s={session} />
        <IconButton size="s" label={session.pinned ? 'Unpin' : 'Pin'} onClick={() => store.setPinned(session.id, !session.pinned)}>{session.pinned ? <PushPinSlash /> : <PushPin />}</IconButton>
        <IconButton size="s" label="Stop" onClick={() => store.stop(session.id)}><Stop /></IconButton>
      </div>
    </div>
    </>
  )
}

/** A still of the agent's tab, refreshed every few seconds while it shows and the page is in front. */
function TabStill({ tabId, url }: { tabId: string; url?: string }) {
  const [src, setSrc] = useState<string | null>(null)
  useEffect(() => {
    let live = true
    let last: string | null = null
    const load = async () => {
      if (document.visibilityState !== 'visible') return
      try {
        const u = await store.blobUrl(`/api/browser/tabs/${encodeURIComponent(tabId)}/snapshot?width=240`)
        if (!live) return URL.revokeObjectURL(u)
        if (last) URL.revokeObjectURL(last)
        last = u
        setSrc(u)
      } catch { /* the tab may be gone; the card still shows the host */ }
    }
    load()
    const t = setInterval(load, 5000)
    return () => { live = false; clearInterval(t); if (last) URL.revokeObjectURL(last) }
  }, [tabId])
  let host = ''
  try { host = url ? new URL(url).host.replace(/^www\./, '') : '' } catch { /* not a URL */ }
  return (
    <div className="tab-still">
      {src ? <img src={src} alt={`The agent's tab: ${host}`} /> : <span className="muted small">{host || 'Browser'}</span>}
      <span className="live-tag"><span className="dot" />LIVE</span>
    </div>
  )
}

/** What holding a finger on a chat's row (or a right click) offers; with a mouse the row's own buttons do Pin and Delete. */
function ChatSheet({ s, onClose, onDelete, working }: { s: Session; onClose: () => void; onDelete?: () => void; working?: boolean }) {
  const projects = useStore((st) => st.projects)
  const project = projectOf(s, projects)
  return (
    <ActionSheet title={s.title} onClose={onClose}>
      {canHaveProject(s, projects) && <MenuItem icon={<Folder />} aside={project?.name} onClick={() => openProjects({ what: 'pick', chat: s.id })}>{project ? 'Move to another project' : 'Add to a project'}</MenuItem>}
      <MenuItem icon={s.pinned ? <PushPinSlash /> : <PushPin />} onClick={() => store.setPinned(s.id, !s.pinned)}>{s.pinned ? 'Unpin' : 'Pin'}</MenuItem>
      {working && <MenuItem icon={<Stop />} onClick={() => store.stop(s.id)}>Stop</MenuItem>}
      {!working && !s.unread && <MenuItem icon={<EnvelopeSimple />} onClick={() => store.markUnread(s.id)}>Mark unread</MenuItem>}
      {!working && <MenuItem icon={<Archive />} onClick={() => store.patchSession(s.id, { archived: !s.archived })}>{s.archived ? 'Unarchive' : 'Archive'}</MenuItem>}
      {onDelete && <MenuItem icon={<Trash />} danger onClick={onDelete}>Delete</MenuItem>}
    </ActionSheet>
  )
}

/** With a mouse, on the row itself. */
function ProjectButton({ s }: { s: Session }) {
  const projects = useStore((st) => st.projects)
  if (!canHaveProject(s, projects)) return null
  return <IconButton size="s" label={projectOf(s, projects) ? 'Move to another project' : 'Add to a project'} onClick={() => openProjects({ what: 'pick', chat: s.id })}><Folder /></IconButton>
}

/** [project]: with its project's name, for a row outside it. */
function TaskRow({ s, open, project }: { s: Session; open: boolean; project?: boolean }) {
  const engines = useStore((st) => st.engines)
  const sessions = useStore((st) => st.sessions)
  const [confirm, setConfirm] = useState(false)
  const [held, setHeld] = useState(false)
  const hold = useLongPress(() => setHeld(true))
  const parent = s.parent_id ? sessions.find((x) => x.id === s.parent_id)?.title ?? s.parent_title : null
  const side = sideLabel(s)
  return (
    <>
    {held && <ChatSheet s={s} onClose={() => setHeld(false)} onDelete={() => setConfirm(true)} />}
    <div className={`task-row${open ? ' open' : ''}${s.unread ? ' unread' : ''}`} data-chat={s.id} onClick={() => navigate(`/chat/${s.id}`)} {...hold} role="link" tabIndex={0}
      onKeyDown={(e) => { if (e.key === 'Enter') navigate(`/chat/${s.id}`) }}>
      <CrewFace look={lookFor(s.engine, engines)} state={faceOf(s)} size={28} animate={false} />
      <div className="grow col min0">
        <div className="row-title">
          {s.routine_id && <CalendarBlank className="primary-ink inline-icon" />}
          {s.pinned && <PushPin weight="fill" className="primary-ink inline-icon" />}
          <span className="ellipsis">{s.title}</span>
          {side && <span className="tag">{side}</span>}
          {(s.waiting_on?.length ?? 0) > 0 && <span className="tag">waiting on {s.waiting_on!.length}</span>}
        </div>
        {parent && <div className="small primary-ink ellipsis">↳ {parent}</div>}
        {(s.last_text || project) && <div className="small preview row-line">{project && <ProjectTag s={s} />}{s.last_text && <span className="ellipsis">{plainPreview(s.last_text)}</span>}</div>}
      </div>
      <div className="col end">
        <span className={`small ${s.unread ? 'primary-ink' : 'muted'}`}>{shortAge(s.updated_at)}</span>
        {s.unread && <span className="unread-dot" aria-label="Unread reply" />}
      </div>
      <div className="row-actions" onClick={(e) => e.stopPropagation()}>
        <ProjectButton s={s} />
        <IconButton size="s" label={s.pinned ? 'Unpin' : 'Pin'} onClick={() => store.setPinned(s.id, !s.pinned)}>{s.pinned ? <PushPinSlash /> : <PushPin />}</IconButton>
        <IconButton size="s" label="Delete" onClick={() => setConfirm(true)}><Trash /></IconButton>
      </div>
      {confirm && (
        <div className="confirm" onClick={(e) => e.stopPropagation()}>
          <span className="grow">Delete “{s.title}” and its chat?</span>
          <Button variant="text" onClick={() => setConfirm(false)}>Cancel</Button>
          <Button variant="danger" onClick={() => { setConfirm(false); store.deleteSession(s.id) }}>Delete</Button>
        </div>
      )}
    </div>
    </>
  )
}
