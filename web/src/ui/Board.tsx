/**
 * The task board (`/board`, the app's BoardScreen.kt): ideas and tasks as cards in six stages, kept in order by a
 * manager agent (server board.py). On a computer six columns side by side, with cards dragged between them; on a phone
 * one list by stage, what waits for the owner first. Only cards added to the board are here: other chats are one line
 * of the memory strip. Its dialogs are in BoardDialogs.tsx, a card's page in CardPage.tsx.
 */
import { useEffect, useRef, useState, type DragEvent } from 'react'
import { ArrowBendDownRight, ArrowBendLeftUp, ArrowsClockwise, DotsThree, Plus } from '@phosphor-icons/react'
import {
  LIST_STAGES, STAGES, STAGE_TITLE, cardLine, cardTime, cardsByStage, madeIn, needsYou, outsideWords, placeOf, stagesFor, toCheck, usedWords, weightOf,
  type Board as BoardState, type BoardCard, type BoardResources, type Stage,
} from '../lib/board'
import { isTouch, usePhone } from '../lib/device'
import { shortAge } from '../lib/format'
import { isBusy } from '../lib/models'
import { draftWords } from '../lib/refs'
import { store, useStore } from '../lib/store'
import { WaitCard } from './Waits'
import { blockerAction, blockerLabel } from '../lib/board'
import { CardMenuItems, MANAGER_LOOK, ManagerFace, managerFace, moveTo, openBoard, useStarting, useUnsavedIdea } from './BoardDialogs'
import { CrewFace, faceOf, lookFor, type FaceState } from './CrewFace'
import { navigate } from './nav'
import { ActionSheet, Button, Chip, IconButton, Menu, Popover, cx, useLongPress } from './kit'

const RESOURCES_EVERY = 15_000
/** How long Backlog is on a phone until Show all. */
const BACKLOG_SHOWN = 5

/** Asks for the memory in use while the board is in sight. */
function useResources(online: boolean) {
  useEffect(() => {
    if (!online) return
    const look = () => { if (document.visibilityState === 'visible') void store.loadBoardResources() }
    look()
    const timer = setInterval(look, RESOURCES_EVERY)
    document.addEventListener('visibilitychange', look)
    return () => { clearInterval(timer); document.removeEventListener('visibilitychange', look) }
  }, [online])
}

/** The times count down while nothing else changes. */
function useMinute() {
  const [now, setNow] = useState(Date.now)
  useEffect(() => { const t = setInterval(() => setNow(Date.now()), 30_000); return () => clearInterval(t) }, [])
  return now
}

export function Board() {
  const board = useStore((s) => s.board)
  const cards = useStore((s) => s.cards)
  const use = useStore((s) => s.boardResources)
  const online = useStore((s) => s.connection.kind === 'online')
  const phone = usePhone()
  useResources(online && !!board)
  const now = useMinute()
  if (!board) return <div className="center-empty muted">{online ? 'This Krewd server has no board yet. Update and restart it, then the board shows here.' : 'The board shows once Krewd is connected.'}</div>
  const stages = cardsByStage(cards)
  const props = { board, stages, now }
  return (
    <div className="board">
      <header className="board-head">
        <h1 className="wordmark small grow">Board</h1>
        <button type="button" className="board-manager" title="The manager" onClick={() => openBoard({ what: 'manager' })}><ManagerFace board={board} size={34} />{!phone && 'Manager'}</button>
        <Button variant="primary" icon={<ArrowsClockwise weight="bold" className={board.sweeping ? 'spin' : undefined} />} disabled={!online || board.sweeping} title="The manager reads the new cards, writes their prompts and plans the order" onClick={() => void store.sweepBoard()}>{board.sweeping ? 'Sweeping' : 'Sweep'}</Button>
      </header>
      {phone ? <StageList {...props} use={use} empty={!cards.length} /> : <><Strip use={use} board={board} />{!cards.length && <p className="muted board-empty">{EMPTY}</p>}<Columns {...props} /></>}
    </div>
  )
}

const EMPTY = 'Nothing on the board yet. Drop an idea: a few words are enough. When you assign it, the manager writes the prompt, plans what it needs and starts it when the computer has room.'

/** The computer's memory, what chats outside the board take of it, and the manager's one line. */
function Strip({ use, board }: { use: BoardResources | null; board: BoardState }) {
  const retry = useStore((s) => s.waits.find((w) => w.manager && w.session_id === board.session_id))
  const outside = use && outsideWords(use)
  return (
    <section className="board-strip" aria-label="Memory and the manager">
      {use && <div className="board-bars">
        <Memory label="RAM" used={use.ram_used} outside={use.outside?.ram ?? 0} total={use.ram_total} />
        {use.gpu_total > 0 && <Memory label="GPU" used={use.gpu_used} outside={use.outside?.vram ?? 0} total={use.gpu_total} />}
      </div>}
      {outside && <div className="board-outside"><i />{outside}</div>}
      <button type="button" className="board-note" title="The manager" onClick={() => openBoard({ what: 'manager' })}>
        <CrewFace look={MANAGER_LOOK} state={managerFace(board)} size={28} label="The manager" />
        <span>{board.sweeping ? 'Sweeping the board: planning the new cards and their order.' : board.status === 'working' ? 'Thinking about the board…' : board.note}</span>
      </button>
      {retry && <WaitCard wait={retry} open={false} />}
    </section>
  )
}

function Memory({ label, used, outside, total }: { label: string; used: number; outside: number; total: number }) {
  const all = total > 0 ? Math.min(1, used / total) : 0
  const out = total > 0 ? Math.min(all, outside / total) : 0
  return (
    <div className="board-memory">
      <div><span className="muted">{label}</span><b>{usedWords(used, total)}</b></div>
      {/* What the board and the machine use, then the part of the chats outside the board. */}
      <div className={cx('memory-bar', all > 0.92 && 'full')}><i style={{ width: `${(all - out) * 100}%` }} /><i className="outside" style={{ width: `${out * 100}%` }} /></div>
    </div>
  )
}

interface Shown { board: BoardState; stages: Record<Stage, BoardCard[]>; now: number }

/** The card being dragged (its id is not readable while it is over a column, only when dropped). */
let dragged: BoardCard | null = null

function Columns({ board, stages, now }: Shown) {
  const [over, setOver] = useState<{ stage: Stage; before: string | null } | null>(null)
  const [held, setHeld] = useState<BoardCard | null>(null)
  const end = () => { dragged = null; setHeld(null); setOver(null) }
  const allowed = (stage: Stage) => !!dragged && (stage === dragged.stage ? stage === 'assigned' : stagesFor(dragged).includes(stage))
  const onDragOver = (stage: Stage) => (e: DragEvent<HTMLElement>) => {
    if (!allowed(stage)) { if (dragged) setOver(null); return }
    e.preventDefault()
    e.dataTransfer.dropEffect = 'move'
    // Only in Assigned does the place matter: before the first card whose middle is under the pointer.
    const rows = stage === 'assigned' ? Array.from(e.currentTarget.querySelectorAll<HTMLElement>('[data-card]')).filter((r) => r.dataset.card !== dragged!.id) : []
    const next = rows.find((r) => { const b = r.getBoundingClientRect(); return e.clientY < b.top + b.height / 2 })?.dataset.card ?? null
    if (over?.stage !== stage || over.before !== next) setOver({ stage, before: next })
  }
  const onDrop = (stage: Stage) => (e: DragEvent) => {
    if (!dragged || !allowed(stage)) return
    e.preventDefault()
    if (stage === 'assigned') void store.moveCard(dragged.id, stage, true, over?.before ?? null)
    else moveTo(dragged, stage)
    end()
  }
  return (
    <div className="board-columns">
      {STAGES.map((stage) => (
        <section key={stage} className={cx('board-column', over?.stage === stage && 'over', held && !allowed(stage) && held.stage !== stage && 'closed')} aria-label={STAGE_TITLE[stage]}
          onDragOver={onDragOver(stage)} onDrop={onDrop(stage)} onDragLeave={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node)) setOver((o) => (o?.stage === stage ? null : o)) }}>
          <div className="column-head"><h2>{STAGE_TITLE[stage]}</h2><span className="count">{stages[stage].length}</span><span className="grow" /><OrderLink stage={stage} cards={stages[stage]} board={board} short /></div>
          <div className="column-cards">
            {stage === 'backlog' && <IdeaBar />}
            <div className="card-group">
              {stages[stage].map((c) => (
                <CardRow key={c.id} card={c} board={board} now={now} place={stage === 'assigned' ? placeOf(c, stages.assigned) : null}
                  drop={over?.stage === stage && over.before === c.id} held={held?.id === c.id} onDrag={(on) => { if (on) { dragged = c; setTimeout(() => setHeld(c)) } else end() }} />
              ))}
              {over?.stage === stage && stage === 'assigned' && over.before === null && <div className="drop-line" />}
            </div>
          </div>
        </section>
      ))}
    </div>
  )
}

/** Whose order the Assigned cards are in; the manager's chat says why. */
function OrderLink({ stage, cards, board, short }: { stage: Stage; cards: BoardCard[]; board: BoardState; short?: boolean }) {
  if (stage !== 'assigned') return null
  const words = cards.some((c) => c.by_owner) ? (short ? 'Yours' : 'Your order') : cards.some((c) => c.planned_at) ? (short ? 'Why?' : "Manager's order") : null
  return words && <Button variant="link" disabled={!board.session_id} title={short && words === 'Yours' ? 'Your order; the rest is the manager\'s: its chat' : words === 'Why?' ? "The manager's order: its chat says why" : "The manager's chat"} onClick={() => navigate(`/chat/${board.session_id}`)}>{words}</Button>
}

/** One tap to drop an idea; it shows the start of one not saved yet. */
function IdeaBar({ float }: { float?: boolean }) {
  const d = useUnsavedIdea()
  const words = draftWords(d.text).replace(/\s+/g, ' ') || (d.uploads.length ? (d.uploads.length === 1 ? '1 file waits in your new card' : `${d.uploads.length} files wait in your new card`) : '')
  return <button type="button" className={cx('idea-bar', float && 'glass float')} onClick={() => openBoard({ what: 'new' })}><Plus /><span className={cx('ellipsis', !words && 'muted')}>{words || 'Drop an idea…'}</span></button>
}

/** On a phone: the memory, the stages as chips that go to their place, and one list. */
function StageList({ board, stages, now, use, empty }: Shown & { use: BoardResources | null; empty: boolean }) {
  const [allBacklog, setAllBacklog] = useState(false)
  const [showDone, setShowDone] = useState(false)
  const list = useRef<HTMLDivElement>(null)
  const jump = (stage: Stage) => {
    if (stage === 'done') setShowDone(true)
    requestAnimationFrame(() => list.current?.querySelector(`[data-stage=${stage}]`)?.scrollIntoView({ behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'start' }))
  }
  return (
    <>
      <div className="board-list" ref={list}>
        <Strip use={use} board={board} />
        <div className="stage-chips">{STAGES.map((s) => <Chip key={s} disabled={!stages[s].length} meta={stages[s].length} onClick={() => jump(s)}>{STAGE_TITLE[s]}</Chip>)}</div>
        {empty && <p className="muted board-empty">{EMPTY}</p>}
        {LIST_STAGES.filter((s) => stages[s].length).map((stage) => {
          const all = stages[stage]
          const shown = stage === 'backlog' && !allBacklog ? all.slice(0, BACKLOG_SHOWN) : stage === 'done' && !showDone ? [] : all
          return (
            <section key={stage} data-stage={stage} aria-label={STAGE_TITLE[stage]}>
              <div className="column-head"><h2>{STAGE_TITLE[stage]}</h2><span className="count">{all.length}</span><span className="grow" />
                <OrderLink stage={stage} cards={all} board={board} />
                {stage === 'backlog' && all.length > BACKLOG_SHOWN && <Button variant="link" onClick={() => setAllBacklog(!allBacklog)}>{allBacklog ? 'Show less' : 'Show all'}</Button>}
                {stage === 'done' && <Button variant="link" onClick={() => setShowDone(!showDone)}>{showDone ? 'Hide' : 'Show'}</Button>}
              </div>
              <div className="card-group">{shown.map((c) => <CardRow key={c.id} card={c} board={board} now={now} place={stage === 'assigned' ? placeOf(c, all) : null} />)}</div>
            </section>
          )
        })}
      </div>
      <IdeaBar float />
    </>
  )
}

export function useCardFace(card: BoardCard): FaceState {
  const session = useStore((s) => s.sessions.find((x) => x.id === card.session_id))
  const live = useStore((s) => (card.session_id ? s.live[card.session_id] : undefined))
  if (card.stage === 'paused') return 'asleep'
  if (needsYou(card)) return 'needs'
  if (card.stage === 'progress') return session && isBusy(session) ? faceOf(session, live) : 'thinking'
  return 'done'
}

function CardRow({ card, board, now, place, drop, held, onDrag }: {
  card: BoardCard; board: BoardState; now: number; place: string | null
  /** The dragged card would go in front of this one; this one is the dragged card. */
  drop?: boolean; held?: boolean; onDrag?: (on: boolean) => void
}) {
  const engines = useStore((s) => s.engines)
  const face = useCardFace(card)
  const starting = useStarting(card.id)
  const [menu, setMenu] = useState(false)
  const hold = useLongPress(() => setMenu(true))
  const touch = isTouch()
  const open = () => navigate(cardPath(card))
  const time = starting ? 'starting' : cardTime(card, board.times, now) ?? shortAge(card.stage_at, now)
  const line = cardLine(card, board.blocked)
  return (
    <>
      {drop && <div className="drop-line" />}
      <article className={cx('board-card', held && 'held')} data-card={card.id} {...hold} onClick={open} draggable={!!onDrag && !touch}
        onDragStart={(e) => { e.dataTransfer.effectAllowed = 'move'; e.dataTransfer.setData('text/plain', card.title); onDrag?.(true) }} onDragEnd={() => onDrag?.(false)}>
        {place !== null ? <span className="card-place">{place}</span> : card.stage !== 'backlog' && <CrewFace look={lookFor(card.engine ?? board.engine, engines)} state={face} size={26} animate={card.stage === 'progress'} />}
        <div className="grow min0">
          <div className="card-top">
            <button type="button" className="card-title" onClick={(e) => { e.stopPropagation(); open() }}>{card.title}</button>
            {time && !onDrag && <span className="card-time">{time}</span>}
          </div>
          {line && <div className={cx('card-line', (needsYou(card) || card.asks) && 'needs-words')}>{line}</div>}
          {/* A column is too narrow for the time beside the title. */}
          <CardChips card={card} time={onDrag && time} />
          {card.stage === 'progress' && card.progress != null && <div className="bar card-progress" role="img" aria-label={`${card.progress}% done`}><span style={{ width: `${card.progress}%` }} /></div>}
          {needsYou(card) && <div className="card-actions" onClick={(e) => e.stopPropagation()}>
            <Button variant="needs" size="s" onClick={open}>{blockerAction(card)}</Button>
            <Button size="s" onClick={() => void store.pauseCard(card.id)}>Pause it</Button>
          </div>}
        </div>
        {!touch && (
          <span className={cx('card-more', menu && 'open')} onClick={(e) => e.stopPropagation()}>
            <Popover open={menu} onClose={() => setMenu(false)} placement="down-end" trigger={<IconButton size="s" label="Move or change this card" active={menu} onClick={() => setMenu(!menu)}><DotsThree weight="bold" /></IconButton>}>
              <Menu wide><CardMenuItems card={card} onDone={() => setMenu(false)} /></Menu>
            </Popover>
          </span>
        )}
      </article>
      {touch && menu && <ActionSheet title={card.title} onClose={() => setMenu(false)}><CardMenuItems card={card} /></ActionSheet>}
    </>
  )
}

/** What a click on a card opens: its chat once it has one, else its page. */
export const cardPath = (card: BoardCard) => (card.session_id ? `/chat/${card.session_id}` : `/board/${card.id}`)

/** What a card is, in chips: its project, what it needs, and what it waits for. Its [page] has controls for the first ones. */
export function CardChips({ card, page, time }: { card: BoardCard; page?: boolean; time?: string }) {
  const over = card.stage === 'done' || card.stage === 'review'
  const open = card.stage === 'assigned' || card.stage === 'backlog'
  const files = card.files?.length ?? 0
  const weight = weightOf(card)
  const cards = useStore((s) => s.cards)
  const sessions = useStore((s) => s.sessions)
  const made = madeIn(cards, card.session_id)
  const from = open && !page ? card.from_chat : null
  const chips: [string, string][] = []
  if (!page && card.urgent && !over) chips.push(['Urgent', 'urgent'])
  if (needsYou(card)) chips.push([blockerLabel(card), 'needs'])
  if (!page && card.project) chips.push([card.project, ''])
  if (weight && !over) chips.push([weight, card.heavy ? 'needs' : 'light'])
  if (open && card.asks) chips.push(['Question for you', 'needs'])
  else if (open && toCheck(card)) chips.push(['Prompt to check', 'needs'])
  if (card.stage === 'assigned' && !card.planned_at) chips.push(['Not planned yet', ''])
  if (card.parked) chips.push(['Your changes wait', ''])
  if (card.stage === 'backlog' && files) chips.push([files === 1 ? '1 file' : `${files} files`, ''])
  if (!chips.length && !time && !made.length && !from) return null
  const madeWords = made.length === 1 ? 'Made 1 card' : `Made ${made.length} cards`
  return <div className="card-chips">{time && <span className="card-time">{time}</span>}{chips.map(([text, tone]) => <span key={text} className={cx('card-chip', tone)}>{text}</span>)}
    {/* The two ways between a card and the chat that made it. On the board only words: a press anywhere on a card opens that card, and the links are inside. */}
    {made.length > 0 && (page
      ? <button type="button" className="card-chip link" title={made.map((c) => c.title).join('\n')}
        onClick={() => navigate(made.length === 1 ? cardPath(made[0]) : `/chat/${card.session_id}`)}><ArrowBendDownRight />{madeWords}</button>
      : <span className="card-origin"><ArrowBendDownRight />{madeWords}</span>)}
    {from && <span className="card-origin"><ArrowBendLeftUp /><span className="ellipsis">From: {sessions.find((s) => s.id === from.id)?.title ?? from.title}</span></span>}
  </div>
}
