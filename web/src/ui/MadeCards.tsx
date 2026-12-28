/**
 * The cards a turn put on the task board, under its reply (the app's `ui/MadeCards.kt`): each stands as it is on the
 * board now, opens on a click, and can be assigned here. This chat lists the same rows (`panel`).
 */
import { useState } from 'react'
import { CaretRight, Kanban } from '@phosphor-icons/react'
import { madeLine, type BoardCard, type CardRef } from '../lib/board'
import { store, useStore } from '../lib/store'
import { cardPath, useCardFace } from './Board'
import { CrewFace, lookFor } from './CrewFace'
import { navigate } from './nav'
import { Button, cx } from './kit'

export function MadeCards({ cards }: { cards: CardRef[] }) {
  const all = useStore((s) => s.cards)
  const online = useStore((s) => s.connection.kind === 'online')
  // Assigned from here: Undo stands where Assign was, until the manager has planned the card.
  const [assigned, setAssigned] = useState<string[]>([])
  const waiting = cards.filter((c) => all.find((x) => x.id === c.id)?.stage === 'backlog').map((c) => c.id)
  const assign = async (ids: string[]) => {
    setAssigned((was) => [...new Set([...was, ...ids])])
    for (const id of ids) await store.moveCard(id, 'assigned') // one by one: they keep their order
  }
  return (
    <section className="made-cards" aria-label="Added to the board">
      <div className="made-head"><span className="grow">{cards.length === 1 ? 'Added to the board' : `${cards.length} cards added to the board`}</span>
        {waiting.length > 1 && <Button variant="link" disabled={!online} onClick={() => void assign(waiting)}>Assign all</Button>}</div>
      <div className="card-group">
        {cards.map((c) => <MadeRow key={c.id} made={c} undo={assigned.includes(c.id)} onAssign={() => void assign([c.id])}
          onUndo={() => { setAssigned((was) => was.filter((x) => x !== c.id)); void store.moveCard(c.id, 'backlog') }} />)}
      </div>
    </section>
  )
}

/** One card. In the [panel] it only opens. */
export function MadeRow({ made, panel, undo, onAssign, onUndo }: { made: CardRef; panel?: boolean; undo?: boolean; onAssign?: () => void; onUndo?: () => void }) {
  const card = useStore((s) => s.cards.find((c) => c.id === made.id))
  const chat = useStore((s) => s.sessions.some((x) => x.id === made.id)) // a card's chat has its id, also off the board
  const times = useStore((s) => s.board?.times)
  const online = useStore((s) => s.connection.kind === 'online')
  const path = card ? cardPath(card) : chat ? `/chat/${made.id}` : null
  const { text, tone } = card ? madeLine(card, times) : { text: 'Not on the board any more', tone: '' }
  const canUndo = undo && card?.stage === 'assigned' && !card.planned_at
  const act = panel ? null : card?.stage === 'backlog' ? <Button disabled={!online} onClick={onAssign}>Assign</Button>
    : canUndo ? <Button variant="text" disabled={!online} onClick={onUndo}>Undo</Button> : null
  return (
    <div className={cx('made-row', panel && 'in-panel', !card && 'gone')}>
      <button type="button" className="made-open" disabled={!path} onClick={() => navigate(path!)}>
        {card?.session_id ? <CardFace card={card} /> : <span className="made-mark"><Kanban /></span>}
        <span className="grow min0 col"><span className="title-s two-lines">{card?.title ?? made.title}</span><span className={cx('small ellipsis', tone ? `made-${tone}` : 'muted')}>{text}</span></span>
        {!act && path && <CaretRight className="muted" />}
      </button>
      {act}
    </div>
  )
}

function CardFace({ card }: { card: BoardCard }) {
  const engines = useStore((s) => s.engines)
  const engine = useStore((s) => card.engine ?? s.board?.engine)
  return <span className="made-mark bare"><CrewFace look={lookFor(engine, engines)} state={useCardFace(card)} size={30} animate={card.stage === 'progress'} /></span>
}
