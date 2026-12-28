/**
 * The bottom panel: the settings behind the agent pill, in the keyboard's place under a message box (the app's
 * `BottomSlot.kt` and `BottomPanel.kt`). On a phone the room under the box holds the keyboard or the panel, one at a time and
 * both the same height (`--kb`, lib/device.ts), so going from one to the other moves nothing. It closes with the pill,
 * by writing again or with Back; nothing in it closes it but what leaves the page. On a larger screen, where no
 * keyboard takes room, it is a card over the box instead, which also closes on a click outside.
 */
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { Archive, CaretRight, Clock, EnvelopeSimple, Files, Folder, Globe, Plus, PushPin, PushPinSlash, Trash } from '@phosphor-icons/react'
import type { ConfigOption, EngineInfo, Session } from '../lib/models'
import { sideLabel } from '../lib/models'
import type { LinkedChat } from '../lib/linked'
import { keyboardNow, useKeyboard, usePhone } from '../lib/device'
import { ago, chatStarted, contextLine } from '../lib/format'
import { madeIn } from '../lib/board'
import { countWords } from '../lib/chatFiles'
import { canHaveProject, projectOf } from '../lib/projects'
import { store, useStore, type LiveInfo } from '../lib/store'
import { AgentOptions, CrewPicker } from './AgentOptions'
import { useChatFiles } from './ChatFiles'
import { CrewFace, faceOf, faceOfEngine, lookFor } from './CrewFace'
import { MadeRow } from './MadeCards'
import { contextTone } from './MessageBox'
import { closeLayer, navigate, openLayer } from './nav'
import { Button, Popover, Segments, ToggleRow, cx } from './kit'

/** What the bottom panel shows. A new task has only the agent. */
export type PanelTab = 'agent' | 'chat'

export interface BottomSlot {
  /** The open panel's tab. */
  panel: PanelTab | null
  /** The tab to draw, also while the panel makes way. */
  drawn: PanelTab | null
  /** The panel keeps its room (also until the keyboard it makes way for is there). */
  held: boolean
  slides: boolean
  /** On a phone: the keyboard or the panel is open, so the owner writes or changes settings, and does not read. */
  inUse: boolean
  /** The agent pill: opens [tab], or closes the open panel, back to the keyboard it replaced. */
  toggle: (tab: PanelTab) => void
  open: (tab: PanelTab) => void
  close: () => void
  /** The box is put away to read: whatever is open goes. */
  clear: () => void
  /** A text of the message box took the caret: the panel makes way for the keyboard. */
  writing: () => void
}

/** How long a keyboard may take to come; one that takes no room (a real one) never does. */
const ARRIVAL_MS = 700
const SLIDE_MS = 240

const putKeyboardAway = () => (document.activeElement as HTMLElement | null)?.blur?.()

/** [write] puts the caret back into the message box. */
export function useBottomSlot(write: () => void): BottomSlot {
  const phone = usePhone()
  const keyboard = useKeyboard()
  const [panel, setPanel] = useState<PanelTab | null>(null)
  const [drawn, setDrawn] = useState<PanelTab | null>(null)
  const [awaiting, setAwaiting] = useState(false)
  const [slides, setSlides] = useState(true)
  const overKeyboard = useRef(false)

  useEffect(() => {
    if (!awaiting) return
    const t = setTimeout(() => { setSlides(true); setAwaiting(false) }, ARRIVAL_MS)
    return () => clearTimeout(t)
  }, [awaiting])
  // The panel's content goes once it is out of sight.
  useEffect(() => {
    if (panel || awaiting) return
    const t = setTimeout(() => setDrawn(null), SLIDE_MS)
    return () => clearTimeout(t)
  }, [panel, awaiting])
  useEffect(() => closeLayer, [])

  const shut = () => { setSlides(true); setPanel(null); setAwaiting(false) }
  const slot: BottomSlot = {
    panel, drawn, slides,
    held: !!panel || awaiting,
    inUse: phone && (!!panel || awaiting || keyboard.open),
    toggle: (tab) => {
      if (!panel) slot.open(tab)
      else if (phone && overKeyboard.current) write()
      else slot.close()
    },
    open: (tab) => {
      setPanel(tab)
      setDrawn(tab)
      if (panel || !phone) return
      overKeyboard.current = keyboardNow().open
      setSlides(!overKeyboard.current)
      setAwaiting(false)
      if (overKeyboard.current) putKeyboardAway()
      openLayer(shut)
    },
    close: () => { if (panel || awaiting) { closeLayer(); shut() } },
    clear: () => { if (phone) putKeyboardAway(); slot.close() },
    writing: () => {
      if (!phone || !panel) return
      closeLayer()
      setSlides(false)
      setPanel(null)
      setAwaiting(true)
    },
  }
  return slot
}

/** The panel itself: on a phone put it last, under the message box; on a larger screen, right over it. */
export function BottomPanel({ slot, children }: { slot: BottomSlot; children: (tab: PanelTab) => ReactNode }) {
  const phone = usePhone()
  const label = slot.drawn === 'chat' ? 'This chat' : 'Agent settings'
  if (!phone) {
    return (
      <Popover open={!!slot.panel} onClose={slot.close} placement="up-start" trigger={<span />}>
        <div className="panel card-panel glass" role="dialog" aria-label={label}>{slot.panel && children(slot.panel)}</div>
      </Popover>
    )
  }
  return (
    <div className={cx('bottom-slot', slot.held && 'held', slot.slides && 'slides')}>
      {slot.drawn && <div className="panel" role="region" aria-label={label}>{children(slot.drawn)}</div>}
    </div>
  )
}

const useOnline = () => useStore((s) => s.connection.kind === 'online')

/** A new task's panel: who does it and how. */
export function TaskPanel({ engines, engine, onEngine, options, selected, onPick, autoApprove, onAutoApprove, modes }: {
  engines: EngineInfo[]; engine: EngineInfo | undefined; onEngine: (id: string) => void
  options: ConfigOption[]; selected: (o: ConfigOption) => string | null; onPick: (o: ConfigOption, value: string) => void
  autoApprove: boolean; onAutoApprove: (v: boolean) => void
  /** Agents that only offer the older ACP modes list. */
  modes: ReactNode
}) {
  const sessions = useStore((s) => s.sessions)
  const live = useStore((s) => s.live)
  return (
    <div className="panel-scroll">
      <div className="sheet-label">Who</div>
      <CrewPicker engines={engines} selected={engine?.id ?? null} onPick={onEngine} faces={Object.fromEntries(engines.map((e) => [e.id, faceOfEngine(e.id, sessions, live)]))} />
      {engine && options.length === 0 && <p className="muted small">{engine.name} has not listed its settings yet. They appear here once it has started.</p>}
      <AgentOptions options={options} selected={selected} onPick={onPick} autoApprove={autoApprove} onAutoApprove={onAutoApprove} />
      {modes}
    </div>
  )
}

/** A chat's panel, in two tabs: the agent pill opens Agent, the chat's title This chat. [onLeave]: the chat is left for its list. */
export function ChatPanel({ tab, onTab, session, linked, onRename, onProject, onSideSession, onLeave }: {
  tab: PanelTab; onTab: (tab: PanelTab) => void; session: Session; linked: LinkedChat[]
  onRename: () => void; onProject: () => void; onSideSession: () => void; onLeave: () => void
}) {
  return (
    <>
      <div className="panel-tabs"><Segments label="Settings of" options={[{ id: 'agent', label: 'Agent' }, { id: 'chat', label: 'This chat' }]} value={tab} onChange={onTab} /></div>
      <div className="panel-scroll" key={tab}>
        {tab === 'agent' ? <AgentTab session={session} /> : <ChatTab session={session} linked={linked} onRename={onRename} onProject={onProject} onSideSession={onSideSession} onLeave={onLeave} />}
      </div>
    </>
  )
}

/** Who works in this chat and how. Changes apply from the agent's next step. */
function AgentTab({ session }: { session: Session }) {
  const engines = useStore((s) => s.engines)
  const online = useOnline()
  const [moveTo, setMoveTo] = useState<string | null>(null)
  const nameOf = (id: string) => engines.find((e) => e.id === id)?.name ?? id
  const options = session.config_options ?? []
  const legacy = !options.some((o) => o.category === 'mode') ? session.modes?.availableModes ?? [] : []
  const { used, size } = session.usage ?? {}
  const context = used !== undefined && size ? Math.min(1, used / size) : null
  const facts = [session.agent && `Harness: ${session.agent.title ?? session.agent.name}`, session.model_used && `Last step ran on ${session.model_used}`].filter(Boolean)
  return (
    <>
      {engines.length > 1 && (
        <>
          <div className="sheet-label">Who</div>
          <CrewPicker engines={engines} selected={moveTo ?? session.engine} onPick={(e) => setMoveTo(e === session.engine ? null : e)} />
        </>
      )}
      {moveTo && (
        <div className="notice panel-notice">
          <b>Switch to {nameOf(moveTo)}?</b>
          {nameOf(moveTo)} continues in this chat. It reads what was said and done here from Krewd, so {nameOf(session.engine)} does not have to be working. Switching back later resumes its own session.
          <div className="actions">
            <Button variant="text" onClick={() => setMoveTo(null)}>Cancel</Button>
            <Button variant="primary" disabled={!online} onClick={() => { void store.switchEngine(session.id, moveTo); setMoveTo(null) }}>Switch</Button>
          </div>
        </div>
      )}
      {options.length === 0 && legacy.length === 0 && <p className="muted small">The agent has not listed its settings for this chat yet.</p>}
      <AgentOptions
        options={options} disabled={!online}
        selected={(o) => o.current}
        onPick={(o, v) => store.patchSession(session.id, { config: { [o.id]: v } })}
        autoApprove={!!session.auto_approve}
        onAutoApprove={(v) => store.patchSession(session.id, { auto_approve: v })}
      />
      {legacy.length > 0 && (
        <div className="option">
          <div className="sheet-label">Mode</div>
          <Segments label="Mode" options={legacy.map((m) => ({ id: m.id, label: m.name }))} value={session.mode} disabled={!online} onChange={(mode) => store.patchSession(session.id, { mode })} />
        </div>
      )}
      {context !== null && (
        <div className="panel-row context-row">
          <span className="grow min0 col">
            <span className={cx('title-s', context >= 0.7 && `tone ${contextTone(context)}`)}>Context {Math.floor(context * 100)}% used</span>
            <span className="small muted">{contextLine(used!, size!)}</span>
            <span className="small muted">{session.compact === 'native' ? "Compact runs the agent's /compact after this turn." : 'Compact starts a fresh session after this turn.'}</span>
          </span>
          <Button variant="text" disabled={!online} onClick={() => store.compact(session.id)}>Compact now</Button>
        </div>
      )}
      {facts.length > 0 && <div className="small muted panel-facts">{facts.join(' · ')}</div>}
    </>
  )
}

/** What a linked chat does now, in words and their colour. */
function linkWords(l: LinkedChat, live?: LiveInfo): [words: string, ink: string] {
  switch (l.state) {
    case 'needs': return ['needs you', 'needs-ink']
    case 'working': return [`working${live?.steps ? `, ${live.steps} step${live.steps === 1 ? '' : 's'}` : ''}`, 'primary-ink']
    case 'waiting': return ['owes this chat a reply', 'primary-ink']
    case 'replied': return ['new reply', 'primary-ink']
    default: return [l.session.status === 'error' ? 'stopped with an error' : `active ${ago(l.session.updated_at)}`, 'muted']
  }
}

/** The chat itself: its name, the chats linked to it, and what can be done with it. */
function ChatTab({ session: s, linked, onRename, onProject, onSideSession, onLeave }: {
  session: Session; linked: LinkedChat[]; onRename: () => void; onProject: () => void; onSideSession: () => void; onLeave: () => void
}) {
  const engines = useStore((st) => st.engines)
  const live = useStore((st) => st.live)
  const parent = useStore((st) => st.sessions.find((x) => x.id === s.parent_id))
  const online = useOnline()
  const projects = useStore((st) => st.projects)
  const project = projectOf(s, projects)
  const started = chatStarted(s.created_at)
  const waits = s.waiting_on?.length ?? 0
  const { list: files } = useChatFiles(s.id)
  const cards = useStore((st) => st.cards)
  const made = useMemo(() => madeIn(cards, s.id), [cards, s.id])
  const row = (chat: Session | undefined, title: string, about: ReactNode) => (
    <button key={chat?.id ?? 'gone'} type="button" className="panel-row" disabled={!chat} onClick={() => navigate(`/chat/${chat!.id}`)}>
      {chat && <CrewFace look={lookFor(chat.engine, engines)} state={faceOf(chat, live[chat.id])} size={26} />}
      <span className="grow min0 col"><span className="title-s ellipsis">{title}</span><span className="small muted ellipsis">{about}</span></span>
      {chat && <CaretRight className="muted" />}
    </button>
  )
  const tile = (icon: ReactNode, label: string, onClick: () => void, danger?: boolean) => (
    <button key={label} type="button" className={cx('panel-row tile-row', danger && 'danger-ink')} onClick={onClick}>{icon}<span className="ellipsis">{label}</span></button>
  )
  return (
    <>
      <div className="panel-row">
        <span className="grow min0 col"><span className="title-s two-lines">{s.title}</span>{started && <span className="small muted">{started}</span>}</span>
        <Button variant="text" onClick={onRename}>Rename</Button>
      </div>
      {canHaveProject(s, projects) && (
        <button type="button" className="panel-row" disabled={!online} onClick={onProject}>
          <Folder className={project ? 'primary-ink' : 'muted'} size={20} />
          <span className="grow min0 col"><span className="title-s ellipsis">{project?.name ?? 'No project'}</span><span className="small muted">Project</span></span>
          <CaretRight className="muted" />
        </button>
      )}

      <button type="button" className="panel-row" onClick={() => navigate(`/chat/${s.id}/files`)}>
        <Files className={files?.total ? 'primary-ink' : 'muted'} size={20} />
        <span className="grow min0 col"><span className="title-s">Files</span><span className="small muted ellipsis">{!files ? 'Everything this chat made' : files.total ? countWords(files.total, files.total) : 'None yet'}</span></span>
        <CaretRight className="muted" />
      </button>

      {made.length > 0 && <>
        <div className="sheet-label">Cards made here</div>
        {made.map((c) => <MadeRow key={c.id} made={c} panel />)}
      </>}

      <div className="sheet-label split"><span className="grow">Linked chats</span>{waits > 0 && <span>Waiting on {waits}</span>}</div>
      {s.parent_id && row(parent, `↑ ${parent?.title ?? s.parent_title ?? 'Parent chat'}`,
        !parent ? 'Parent · not in the list any more' : s.returns ? 'Parent · this chat’s replies go back there' : 'Parent')}
      {s.parent_id && (
        <ToggleRow title="Send replies back" hint={s.returns ? 'Each reply this chat finishes goes to its parent (a sub-agent)' : 'Nothing goes back (a side session)'}
          checked={!!s.returns} disabled={!online} onChange={(returns) => store.patchSession(s.id, { returns })} />
      )}
      {linked.map((l) => {
        const [words, ink] = linkWords(l, live[l.session.id])
        return row(l.session, l.session.title, <>{l.child ? sideLabel(l.session) : 'Asked by this chat'} · <span className={ink}>{words}</span></>)
      })}
      <button type="button" className="panel-row outlined" onClick={onSideSession}><Plus /> New side session</button>

      <div className="sheet-label">Actions</div>
      <div className="panel-tiles">
        {tile(s.pinned ? <PushPinSlash /> : <PushPin />, s.pinned ? 'Unpin' : 'Pin', () => void store.setPinned(s.id, !s.pinned))}
        {tile(<Globe />, 'Watch the browser', () => navigate(s.browser_tab ? `/browser/${s.browser_tab.id}` : '/browser'))}
        {tile(<EnvelopeSimple />, 'Mark unread', () => { void store.markUnread(s.id); onLeave() })}
        {tile(<Archive />, s.archived ? 'Unarchive' : 'Archive', () => { void store.patchSession(s.id, { archived: !s.archived }); if (!s.archived) onLeave() })}
        {s.routine_id && tile(<Clock />, 'Routine', () => navigate(`/routines/${s.routine_id}`))}
        {tile(<Trash />, 'Delete', () => { if (confirm(`Delete “${s.title}” and its chat?`)) { store.deleteSession(s.id); onLeave() } }, true)}
      </div>
    </>
  )
}
