/**
 * What opens over the board, a card's page or a card's chat (the app's BoardSheets.kt): a new card, the manager, the
 * board's agent and its switch, a card that does not fit now, and what could stop for it. One at a time, drawn once by
 * App (`BoardDialogs`); any screen opens one with `openBoard`. A card's menu and its stage pill are here too, since
 * all three screens have them.
 */
import { useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react'
import { ArrowDown, ArrowUp, CaretDown, Note, Trash } from '@phosphor-icons/react'
import {
  blockerLabel, STAGE_TITLE, cardsByStage, minutesWords, needsYou, sizeWords, stagesFor, type Board, type BoardCard, type Stage, type StartAnswer, type StopItem, type StopList,
} from '../lib/board'
import { saveDraft, clearDraft, readDraft } from '../lib/draft'
import { isToday, shortTime, tokensShort } from '../lib/format'
import { settingsSummary, type ConfigOption, type EngineInfo } from '../lib/models'
import { incoming, outgoing } from '../lib/refs'
import { store, useStore } from '../lib/store'
import { isTouch } from '../lib/device'
import { AgentOptions } from './AgentOptions'
import { Composer, draftSignature } from './Composer'
import { CrewFace, lookFor, type Look } from './CrewFace'
import { contextTone } from './MessageBox'
import { navigate } from './nav'
import { Button, Choice, Chip, Dialog, Menu, MenuItem, Popover, Segments, Slider, TextField, ToggleRow, cx } from './kit'

/** The manager is not one of the crew: its own body and colour, whichever agent it runs on. */
export const MANAGER_LOOK: Look = { body: 'egg', color: '#a8c8ff' }

type Open =
  | { what: 'new' } | { what: 'idea'; id: string } | { what: 'manager' } | { what: 'agent' } | { what: 'switch'; engine: string }
  | { what: 'check'; answer: StartAnswer } | { what: 'stops'; id: string } | { what: 'delete'; id: string }

/** The one dialog open, and the cards being started now (so a second click does nothing). */
let ui: { open: Open | null; starting: string[] } = { open: null, starting: [] }
const listeners = new Set<() => void>()
const set = (next: Partial<typeof ui>) => { ui = { ...ui, ...next }; listeners.forEach((f) => f()) }
const useUi = () => useSyncExternalStore((f) => { listeners.add(f); return () => listeners.delete(f) }, () => ui)
export const useStarting = (id: string) => useUi().starting.includes(id)

export function openBoard(open: Open) {
  if (open.what === 'idea') {
    const card = store.state.cards.find((c) => c.id === open.id)
    if (!card) return
    // The idea with its files, in a draft of its own. A file it already has goes back by its path, which is how the server knows it.
    const back = incoming(card.idea, card.files ?? [], [], [], () => crypto.randomUUID())
    saveDraft(ideaDraft(card.id), { text: back.text, chats: [], uploads: (card.files ?? []).map((f, i) => ({ id: f.path, name: f.name, size: f.size ?? 0, mime: f.mime, key: back.keys[i] })) })
  }
  set({ open })
}
const ideaDraft = (id: string) => `card-edit-${id}`

/** Starts a card; when it does not fit, a dialog says why and what can be done. True once it started or waits in line. */
export async function startCard(id: string, how: 'wait' | 'now' | null = null): Promise<boolean> {
  if (ui.starting.includes(id)) return false
  set({ starting: [...ui.starting, id] })
  const answer = await store.startCard(id, how)
  set({ starting: ui.starting.filter((x) => x !== id) })
  if (answer && !answer.started && how === null) {
    // An urgent card asks too, but goes straight to what could stop for it.
    set({ open: answer.card.urgent && answer.check?.can_wait !== false ? { what: 'stops', id } : { what: 'check', answer } })
  }
  return !!answer && (answer.started || how !== null)
}
export const moveTo = (card: BoardCard, stage: Stage) => { if (stage === 'progress') void startCard(card.id); else void store.moveCard(card.id, stage) }

export function BoardDialogs() {
  const { open } = useUi()
  const board = useStore((s) => s.board)
  const cards = useStore((s) => s.cards)
  const card = open && 'id' in open ? cards.find((c) => c.id === open.id) : undefined
  const gone = !!open && (!board || ('id' in open && !card))
  useEffect(() => { if (gone) set({ open: null }) }, [gone])
  if (!open || !board || gone) return null
  // A dialog closed by its own button may have opened the next one: only its own closing clears it.
  const close = () => { if (ui.open === open) set({ open: null }) }
  switch (open.what) {
    case 'new': return <NewCard onClose={close} />
    case 'idea': return <EditIdea key={card!.id} card={card!} onClose={close} />
    case 'manager': return <Manager board={board} onClose={close} />
    case 'agent': return <BoardAgent board={board} onClose={close} />
    case 'switch': return <Switching board={board} target={open.engine} onClose={close} />
    case 'check': return <StartCheck answer={open.answer} onClose={close} />
    case 'stops': return <Stops key={card!.id} card={card!} onClose={close} />
    case 'delete': return (
      <Dialog title="Delete this card?" className="board-dialog small-dialog" onClose={close}>
        <p>{card!.session_id ? `“${card!.title}” leaves the board. Its chat stays under Krewd.` : `“${card!.title}” leaves the board.`}</p>
        <div className="actions">
          <Button variant="text" onClick={close}>Cancel</Button>
          <Button variant="danger" onClick={() => { void store.deleteCard(card!.id); close() }}>Delete</Button>
        </div>
      </Dialog>
    )
  }
}

/** Every stage a card can go to, its place among the Assigned ones, urgent, its page and delete. */
export function CardMenuItems({ card, page = true, onDone }: { card: BoardCard; page?: boolean; onDone?: () => void }) {
  const cards = useStore((s) => s.cards)
  const line = cardsByStage(cards).assigned
  const at = line.findIndex((c) => c.id === card.id)
  const act = (f: () => void) => () => { onDone?.(); f() }
  const hint = (s: Stage) => (s === 'progress' ? (card.session_id ? 'Goes on where it stopped' : 'Starts its agent') : s === 'paused' && card.stage === 'progress' ? 'Stops it and frees its memory' : undefined)
  return (
    <>
      <div className="menu-label">Move to</div>
      {stagesFor(card).map((s) => <MenuItem key={s} hint={hint(s)} onClick={act(() => moveTo(card, s))}>{STAGE_TITLE[s]}</MenuItem>)}
      <hr />
      {at > 0 && <MenuItem icon={<ArrowUp />} onClick={act(() => void store.moveCard(card.id, 'assigned', true, line[at - 1].id))}>Earlier in line</MenuItem>}
      {at >= 0 && at < line.length - 1 && <MenuItem icon={<ArrowDown />} onClick={act(() => void store.moveCard(card.id, 'assigned', true, line[at + 2]?.id ?? null))}>Later in line</MenuItem>}
      <MenuItem checked={!!card.urgent} onClick={act(() => void store.editCard(card.id, { urgent: !card.urgent }))}>Urgent</MenuItem>
      {page && <MenuItem icon={<Note />} hint={card.session_id ? 'The idea, the prompt and the plan' : undefined} onClick={act(() => navigate(`/board/${card.id}`))}>Card details</MenuItem>}
      <MenuItem icon={<Trash />} danger onClick={act(() => openBoard({ what: 'delete', id: card.id }))}>Delete</MenuItem>
    </>
  )
}

/** The stage at the top right of a card's page and of its chat: a click opens the card's menu. */
export function StagePill({ card, page }: { card: BoardCard; page: boolean }) {
  const [open, setOpen] = useState(false)
  return (
    <span className="stage-pill"><Popover open={open} onClose={() => setOpen(false)} placement="down-end"
      trigger={<button type="button" className="float-pill glass" title="Move this card" onClick={() => setOpen(!open)}>
        <span className={cx('nowrap', needsYou(card) && 'needs-words')}>{needsYou(card) ? blockerLabel(card) : STAGE_TITLE[card.stage]}</span> <CaretDown />
      </button>}>
      <Menu wide><CardMenuItems card={card} page={page} onDone={() => setOpen(false)} /></Menu>
    </Popover></span>
  )
}

/** The projects used so far, [none], and a new one, typed. */
export function ProjectPick({ project, none, onPick }: { project: string | null; none: string; onPick: (p: string | null) => void }) {
  // One list for chats and cards; the board's own names from a server without it.
  const projects = useStore((s) => s.projects)
  const names = useStore((s) => s.board?.projects)
  const known = projects ? projects.map((p) => p.name) : names ?? []
  const [open, setOpen] = useState(false)
  const [naming, setNaming] = useState(false)
  const all = project && !known.includes(project) ? [project, ...known] : known
  const pick = (p: string | null) => { setOpen(false); onPick(p) }
  return (
    <>
      <Popover open={open} onClose={() => setOpen(false)}
        trigger={<Chip className="card-control" selected={!!project} onClick={() => setOpen(!open)} trailing={<CaretDown />}>{project ?? (none === 'No project' ? none : 'Project')}</Chip>}>
        <Menu>
          <MenuItem checked={!project} onClick={() => pick(null)}>{none}</MenuItem>
          {all.map((p) => <MenuItem key={p} checked={p === project} onClick={() => pick(p)}>{p}</MenuItem>)}
          <hr />
          <MenuItem checked={false} onClick={() => { setOpen(false); setNaming(true) }}>New project…</MenuItem>
        </Menu>
      </Popover>
      {naming && <TextDialog title="New project" label="Its name" initial="" max={60} onClose={() => setNaming(false)} onSave={(p) => { setNaming(false); onPick(p) }} />}
    </>
  )
}

export function TextDialog({ title, label, initial, rows, max = 200, onClose, onSave }: { title: string; label: string; initial: string; rows?: number; max?: number; onClose: () => void; onSave: (text: string) => void }) {
  const [value, setValue] = useState(initial)
  const ok = !!value.trim() && value.trim() !== initial.trim()
  return (
    <Dialog title={title} className={cx('board-dialog', rows ? 'prompt-dialog' : 'small-dialog')} onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); if (ok) onSave(value.trim()) }}>
        <TextField label={label} value={value} rows={rows} maxLength={rows ? undefined : max} autoFocus onFocus={rows ? undefined : (e) => e.currentTarget.select()} onChange={setValue} />
        <div className="actions"><Button variant="text" onClick={onClose}>Cancel</Button><Button variant="primary" submit disabled={!ok}>Save</Button></div>
      </form>
    </Dialog>
  )
}

const NEW_DRAFT = 'card'
const NEW_ID = 'krewd.card-client'
/** The id a new card is saved under, kept until the server has the card, so trying again never makes two. */
function clientId(): string {
  const kept = localStorage.getItem(NEW_ID) ?? crypto.randomUUID()
  localStorage.setItem(NEW_ID, kept)
  return kept
}
/** An idea typed but not saved yet, for the idea bar: read again each time a dialog opens or closes. */
export function useUnsavedIdea() { useUi(); return readDraft(NEW_DRAFT) }

/** Dropping an idea: a few words, a photo or a whole prompt, into Backlog or straight to Assigned. */
function NewCard({ onClose }: { onClose: () => void }) {
  const online = useStore((s) => s.connection.kind === 'online')
  const [project, setProject] = useState<string | null>(null)
  const [urgent, setUrgent] = useState(false)
  return (
    <Dialog title="New card" className="board-dialog idea-dialog" onClose={onClose}>
      <Composer sheet noChats draftId={NEW_DRAFT} placeholder="A few words, or the whole prompt" autoFocus
        choices={[{ id: 'assign', label: 'Assign', hint: 'The manager plans it in the next sweep, and it starts when the computer has room' }, { id: 'backlog', label: 'Backlog', main: true, hint: 'Keep the idea' }]}
        below={<>
          {!online && <p className="notice error">Not connected. What you write stays here until Krewd is back.</p>}
          <div className="card-controls">
            <ProjectPick project={project} none="From its words" onPick={setProject} />
            <Chip className="card-control" selected={urgent} onClick={() => setUrgent(!urgent)}>Urgent</Chip>
          </div>
        </>}
        onSend={async (text, uploads, _chats, choice) => {
          const saved = await store.addCard({ text, project, urgent, assign: choice === 'assign', attachments: uploads.map((u) => u.id), client_id: clientId() })
          if (!saved) return false
          localStorage.removeItem(NEW_ID)
          clearDraft(NEW_DRAFT) // before the idea bar reads it
          onClose()
          return true
        }} />
    </Dialog>
  )
}

function EditIdea({ card, onClose }: { card: BoardCard; onClose: () => void }) {
  const key = ideaDraft(card.id)
  // What it was, as the composer's own draft says it, so Save needs a change.
  const [was] = useState(() => { const d = readDraft(key); return draftSignature(outgoing(d.text, d.uploads, d.chats)) })
  const leave = () => { clearDraft(key); onClose() }
  return (
    <Dialog title="Your idea" className="board-dialog idea-dialog" onClose={leave}>
      <Composer sheet noChats draftId={key} placeholder="A few words, or the whole prompt" autoFocus={!isTouch()}
        edit={{ was, changed: false, passed: false, onCancel: leave }}
        onSend={async (idea, uploads) => {
          if (!await store.editCard(card.id, { idea, attachments: uploads.map((u) => u.id) })) return false
          onClose()
          return true
        }} />
    </Dialog>
  )
}

/** The manager's face in a ring that shows how full its context is. */
export function ManagerFace({ board, size }: { board: Board; size: number }) {
  const used = contextOf(board)
  return (
    <span className="manager-face" style={{ width: size, height: size }} title={used === null ? undefined : `Its context is ${Math.round(used * 100)}% full`}>
      <svg viewBox="0 0 36 36" aria-hidden>
        <circle cx={18} cy={18} r={16.5} className="ring-track" />
        {!!used && <circle cx={18} cy={18} r={16.5} className={cx('ring-fill', contextTone(used))} strokeDasharray={`${used * 103.7} 103.7`} />}
      </svg>
      <CrewFace look={MANAGER_LOOK} state={managerFace(board)} size={size * 0.7} label="The manager" />
    </span>
  )
}
const contextOf = (b: Board) => (b.session_id && b.usage?.used !== undefined ? Math.min(1, b.usage.used / (b.usage.size || b.context_limit.value)) : null)
export const managerFace = (b: Board) => (b.status === 'failed' ? 'error' : b.sweeping || b.status === 'working' ? 'thinking' : 'idle')

/** "Asleep · swept at 14:10". */
function managerStatus(b: Board): string {
  const now = b.status === 'failed' ? 'Stopped' : b.sweeping ? 'Sweeping the board' : b.status === 'working' ? 'Working' : 'Asleep'
  if (!b.swept_at) return `${now} · not swept yet`
  return `${now} · swept at ${shortTime(b.swept_at)}${isToday(b.swept_at) ? '' : ` on ${new Date(b.swept_at).toLocaleDateString(undefined, { day: 'numeric', month: 'short' })}`}`
}

/** The board's pick for a setting on an agent, else what the agent starts on. */
const pickOf = (o: ConfigOption, config?: Record<string, string>) => {
  const v = config?.[o.id]
  return v !== undefined && o.options.some((c) => c.value === v) ? v : o.current ?? null
}
/** "Opus 5.6 · High · Auto-approve", the board's settings on an agent. */
function agentWords(board: Board, engine: EngineInfo | undefined): string {
  if (!engine) return ''
  const picks = board.picks?.[engine.id]
  return [settingsSummary((engine.config_options ?? []).map((o) => ({ ...o, current: pickOf(o, picks?.config) }))) || engine.name, picks?.auto_approve && 'Auto-approve'].filter(Boolean).join(' · ')
}

/** A line of a dialog: words, and a value or a button at its end. */
function Line({ title, hint, end, children }: { title: string; hint?: string; end?: ReactNode; children?: ReactNode }) {
  return (
    <div className="board-line">
      <div className="board-line-head"><span className="grow min0"><b>{title}</b>{hint && <span className="choice-hint">{hint}</span>}</span>{end}</div>
      {children}
    </div>
  )
}

/** The manager: how full its context is, its agent, when it wakes, its chat, and a sweep. */
function Manager({ board, onClose }: { board: Board; onClose: () => void }) {
  const engines = useStore((s) => s.engines)
  const online = useStore((s) => s.connection.kind === 'online')
  const [fresh, setFresh] = useState(false)
  const used = contextOf(board)
  const chat = board.session_id
  if (fresh) {
    return (
      <Dialog title="Start the manager fresh?" className="board-dialog small-dialog" onClose={() => setFresh(false)}>
        <p>It forgets its own chat and knows only the board: the cards, their plans, your order and what was finished.</p>
        <div className="actions"><Button variant="text" onClick={() => setFresh(false)}>Cancel</Button><Button variant="primary" onClick={() => { setFresh(false); void store.managerCall('fresh') }}>Start fresh</Button></div>
      </Dialog>
    )
  }
  return (
    <Dialog title="Manager" className="board-dialog" onClose={onClose}>
      <div className="manager-head"><ManagerFace board={board} size={44} /><span className="muted">{managerStatus(board)}</span></div>
      <Line title="Context" hint={used === null ? 'Empty: it has not worked yet' : `${tokensShort(board.usage!.used!)} of ${tokensShort(board.usage!.size || board.context_limit.value)} · compacts by itself near the limit`}>
        <div className="bar"><span className={contextTone(used ?? 0)} style={{ width: `${(used ?? 0) * 100}%` }} /></div>
      </Line>
      <div className="board-pair">
        <Choice hint="Keeps a summary" disabled={!online || used === null} onClick={() => void store.managerCall('compact')}>Compact now</Choice>
        <Choice hint="Keeps only the board" disabled={!online || !chat} onClick={() => setFresh(true)}>Start fresh</Choice>
      </div>
      {board.context_limit.supported ? <Limit board={board} disabled={!online} /> : <Line title="Context limit" hint={`${board.engine_name ?? board.engine} sets its own`} />}
      <Line title="Agent for the whole board" hint="The manager and every card">
        {engines.length > 1 && <Segments label="Agent for the whole board" options={engines.map((e) => ({ id: e.id, label: e.name }))} value={board.engine} disabled={!online}
          onChange={(id) => { if (id !== board.engine) openBoard({ what: 'switch', engine: id }) }} />}
        <div className="board-line-head"><span className="grow">{agentWords(board, engines.find((e) => e.id === board.engine))}</span><Button variant="text" size="s" disabled={!online} onClick={() => openBoard({ what: 'agent' })}>Change</Button></div>
      </Line>
      <ToggleRow title="Wakes by itself" hint={`${board.wakes ? 'When a card finishes or fails' : 'Off: the order of the last sweep is followed'} · ${board.wakes_today} today`}
        checked={board.wakes} disabled={!online} onChange={(wakes) => void store.boardSettings({ wakes })} />
      <Line title="Its chat" hint="Why it chose this order, or tell it yours" end={<Button variant="text" size="s" disabled={!chat} onClick={() => { onClose(); navigate(`/chat/${chat}`) }}>Open</Button>} />
      <Button variant="primary" size="l" disabled={!online || board.sweeping} onClick={() => { void store.sweepBoard(); onClose() }}>{board.sweeping ? 'Sweeping…' : 'Sweep the board'}</Button>
    </Dialog>
  )
}

const LIMIT_STEP = 50_000
/** The manager's own context limit, saved once the slider rests. */
function Limit({ board, disabled }: { board: Board; disabled: boolean }) {
  const limit = board.context_limit
  const [value, setValue] = useState(limit.value)
  const pending = useRef<{ value: number; timer: ReturnType<typeof setTimeout> } | null>(null)
  useEffect(() => { if (!pending.current) setValue(limit.value) }, [limit.value])
  const save = () => {
    const p = pending.current
    if (!p) return
    clearTimeout(p.timer)
    pending.current = null
    void store.boardSettings({ context_limit: p.value === limit.default ? null : p.value })
  }
  const latest = useRef(save)
  latest.current = save
  useEffect(() => () => latest.current(), []) // closing keeps the last pick
  return (
    <Slider title="Context limit" hint="Only for the manager. Near it, it compacts by itself." value={value} min={limit.min} max={limit.max} step={LIMIT_STEP} format={tokensShort} disabled={disabled}
      onChange={(v) => { setValue(v); if (pending.current) clearTimeout(pending.current.timer); pending.current = { value: v, timer: setTimeout(() => latest.current(), 700) } }} />
  )
}

/** The one model and effort of the board on its agent; each agent keeps its own. */
function BoardAgent({ board, onClose }: { board: Board; onClose: () => void }) {
  const engine = useStore((s) => s.engines).find((e) => e.id === board.engine)
  const online = useStore((s) => s.connection.kind === 'online')
  const picks = board.picks?.[board.engine]
  const name = board.engine_name ?? board.engine
  return (
    <Dialog title={`${name} on the board`} className="board-dialog" onClose={onClose}>
      <p className="muted">For the manager and every card. A card that already has its chat keeps what you picked there.</p>
      {!engine?.config_options?.length && <p>{name} has not listed its settings yet.</p>}
      <AgentOptions options={engine?.config_options ?? []} selected={(o) => pickOf(o, picks?.config)} disabled={!online}
        onPick={(o, v) => store.boardSettings({ config: { [o.id]: v } })}
        autoApprove={!!picks?.auto_approve} onAutoApprove={(auto_approve) => store.boardSettings({ auto_approve })} />
    </Dialog>
  )
}

/** Moving the whole board to another agent, by hand only. */
function Switching({ board, target, onClose }: { board: Board; target: string; onClose: () => void }) {
  const engine = useStore((s) => s.engines).find((e) => e.id === target)
  const cards = useStore((s) => s.cards)
  const [busy, setBusy] = useState<string | null>(null)
  const to = engine?.name ?? target
  const count = (...stages: Stage[]) => cards.filter((c) => stages.includes(c.stage)).length
  const running = count('progress')
  const go = async (how: 'switch' | 'finish') => { setBusy(how); await store.switchBoard(target, how); onClose() }
  return (
    <Dialog title={`Switch the board to ${to}?`} className="board-dialog" onClose={onClose}>
      <p className="muted">{agentWords(board, engine)}</p>
      {engine?.problem && <div className="notice error">{engine.problem}</div>}
      <Line title="In progress" hint={running ? 'Each goes on in its own chat' : 'Nothing runs now'} end={<b>{running}</b>} />
      <Line title="Paused and Review" hint={`Go on with ${to} when you continue them`} end={<b>{count('paused', 'review')}</b>} />
      <Line title="Assigned" hint={`Start with ${to}`} end={<b>{count('assigned')}</b>} />
      <Line title="Manager" hint="Starts fresh and reads the board" />
      <p className="muted">Same cards, same chats. {to} reads each chat's history from Krewd's machine, so {board.engine_name ?? board.engine} does not have to be working.</p>
      <Choice main disabled={!!busy} busy={busy === 'switch'} onClick={() => void go('switch')}>Switch everything</Choice>
      {running > 0 && <Choice hint="The rest switches now" disabled={!!busy} busy={busy === 'finish'} onClick={() => void go('finish')}>{running === 1 ? 'Let the running card finish first' : `Let the ${running} running cards finish first`}</Choice>}
      <Button variant="text" full onClick={onClose}>Cancel</Button>
    </Dialog>
  )
}

/** The manager says something: its face, and the words. */
function Says({ strong, thinking, children }: { strong?: string; thinking?: boolean; children: ReactNode }) {
  return (
    <div className="manager-says">
      <CrewFace look={MANAGER_LOOK} state={thinking ? 'thinking' : 'idle'} size={30} label="The manager" />
      <div>{strong && <b>{strong}</b>}<div className={strong ? 'muted' : undefined}>{children}</div></div>
    </div>
  )
}

/** A card that does not fit now: wait in line, pick what stops, or leave it. */
function StartCheck({ answer, onClose }: { answer: StartAnswer; onClose: () => void }) {
  const { card, check } = answer
  const [busy, setBusy] = useState(false)
  if (!check) return null
  const time = check.minutes ? minutesWords(check.minutes) : null
  const canWait = check.can_wait !== false
  const wait = async () => { setBusy(true); const ok = await startCard(card.id, 'wait'); setBusy(false); if (ok) onClose() }
  return (
    <Dialog title={card.title} className="board-dialog" onClose={onClose}>
      <p className="muted">You moved this to In progress</p>
      <Says strong={time ? `Better to wait about ${time}.` : canWait ? 'Better to wait.' : 'It does not fit now.'}>{check.text}</Says>
      {canWait && <Choice main busy={busy} onClick={() => void wait()}
        hint={[`Goes first in line${check.ahead_of ? `, ahead of “${check.ahead_of}”` : ''}`, time && `in ~${time}`].filter(Boolean).join(', ')}>Wait, start it for me</Choice>}
      <Choice main={!canWait} hint="You pick what stops first" disabled={busy} onClick={() => openBoard({ what: 'stops', id: card.id })}>Start now…</Choice>
      <Choice disabled={busy} onClick={onClose}>{`Leave it in ${STAGE_TITLE[card.stage]}`}</Choice>
    </Dialog>
  )
}

const GPU_SHOWN = 100 * 2 ** 20
const freed = (i: StopItem) => `Frees ${[sizeWords(i.ram), i.vram >= GPU_SHOWN && `${sizeWords(i.vram)} GPU`].filter(Boolean).join(' + ')}`

function StopWords({ item }: { item: StopItem }) {
  const engines = useStore((s) => s.engines)
  const about = [!item.card_id && 'not on the board', item.status === 'needs' ? 'waiting for you' : item.status === 'idle' ? 'idle, its programs still run' : item.line || 'working', item.enough === false && 'not enough by itself']
    .filter(Boolean).join(' · ')
  return (
    <>
      <CrewFace look={lookFor(item.engine, engines)} state={item.status === 'needs' ? 'needs' : item.status === 'running' ? 'thinking' : 'done'} size={28} />
      <span className="grow min0"><b className="two-lines">{item.title}</b><span className="choice-hint">{about[0].toUpperCase() + about.slice(1)}</span><span className="stop-frees">{freed(item)}</span></span>
    </>
  )
}

/**
 * What stops so that a card can start: the manager's pick on top once it has thought (the owner always decides), every
 * other task that takes memory, then what Krewd cannot trace and so never stops.
 */
function Stops({ card, onClose }: { card: BoardCard; onClose: () => void }) {
  const [list, setList] = useState<StopList | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  const [stopping, setStopping] = useState<string | null>(null)
  const [round, setRound] = useState(0)
  const starting = useStarting(card.id)
  const asked = useRef(false)
  useEffect(() => {
    let timer: ReturnType<typeof setTimeout> | undefined
    let over = false
    const look = async () => {
      // The manager is asked once; then only its answer, and memory that got free, are waited for.
      const ask = !asked.current
      asked.current = true
      let thinking = true
      try {
        const got = await store.cardStops(card.id, ask)
        if (over) return
        thinking = !!got.thinking
        setList(got)
        setProblem(null)
      } catch (e) {
        if (over) return
        setProblem((e as Error).message)
      }
      timer = setTimeout(() => void look(), thinking ? 2_500 : 10_000)
    }
    void look()
    return () => { over = true; clearTimeout(timer) }
  }, [card.id, round])
  const stop = async (item: StopItem) => {
    setStopping(item.session_id)
    const answer = await store.stopFor(card.id, item.session_id)
    setStopping(null)
    if (answer?.started) onClose()
    else setRound((n) => n + 1)
  }
  const start = async (how: 'now' | 'wait') => { if (await startCard(card.id, how)) onClose() }
  const best = list?.items.find((i) => i.session_id === list.suggest?.session_id)
  const rest = list?.items.filter((i) => i !== best) ?? []
  const quiet = !!stopping || starting
  return (
    <Dialog title="What should stop?" className="board-dialog" onClose={onClose}>
      <p>{card.urgent && <b>Urgent · </b>}“{card.title}”{list?.text && ` waits. ${list.text}`}</p>
      {!list && <p className="muted"><span className="spinner" /> {problem ?? 'Measuring what runs…'}</p>}
      {list?.fits && <Choice main disabled={quiet} busy={starting} onClick={() => void start('now')}>It fits now: start it</Choice>}
      {best && (
        <div className="stop-best">
          <div className="stop-row"><StopWords item={best} /></div>
          <Says>{list!.suggest!.why || 'This one costs you the least.'}</Says>
          <Button variant="primary" full disabled={quiet} onClick={() => void stop(best)}>{stopping === best.session_id ? 'Stopping…' : 'Stop and start my card'}</Button>
        </div>
      )}
      {!best && list?.thinking && <Says thinking>Looking for what costs you the least…</Says>}
      {rest.length > 0 && <div className="sheet-label">{best ? 'Or stop another' : 'You can stop'}</div>}
      {rest.map((i) => (
        <div key={i.session_id} className="board-line stop-row"><StopWords item={i} />
          <Button size="s" disabled={quiet} onClick={() => void stop(i)}>{stopping === i.session_id ? 'Stopping…' : 'Stop'}</Button></div>
      ))}
      {list && !list.items.length && !list.fits && <p className="muted">Nothing Krewd started takes that memory.</p>}
      {!!list?.others.length && (
        <p className="small muted">Not from a chat, so Krewd leaves it alone: {list.others.slice(0, 6).map((o) =>
          `${o.name} ${[o.ram >= GPU_SHOWN / 2 && sizeWords(o.ram), o.vram >= GPU_SHOWN / 2 && `${sizeWords(o.vram)} GPU`].filter(Boolean).join(', ')}`.trim()).join(', ')}.</p>
      )}
      {list && <p className="small muted">A stopped card goes to Paused and goes on later in the same chat. Krewd closes what it left running, then starts yours.</p>}
      {list && !list.fits && <Choice hint="Nothing stops; the computer may get slow" disabled={quiet} busy={starting} onClick={() => void start('now')}>Start it anyway</Choice>}
      <Choice disabled={quiet} onClick={() => void start('wait')}>Don't stop anything, wait in line</Choice>
    </Dialog>
  )
}
