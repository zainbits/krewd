/**
 * The pieces a message box is made of, in a chat and for a new task (Composer.tsx): its header, the agent pill, the bar
 * it folds into, and the pill of the linked chats over it. The app has the same in `ui/MessageBox.kt`.
 */
import { useRef, type PointerEvent, type ReactNode } from 'react'
import { ArrowsInSimple, ArrowsOutSimple, CaretDown, CaretUp, PencilSimple } from '@phosphor-icons/react'
import type { ConfigOption, EngineInfo } from '../lib/models'
import { nameOf } from '../lib/models'
import type { LinkedSummary } from '../lib/linked'
import { miniWords } from '../lib/format'
import { CrewFace, faceOf, lookFor, type FaceState, type Look } from './CrewFace'
import { IconButton, cx } from './kit'

/** How much of the screen a chat's message box takes: as its text needs (up to 7 lines), all of it, or one bar. */
export type BoxSize = 'auto' | 'full' | 'mini'

/** From this many lines on the box has its header (the chat's title, full height, minimise). It grows to 7 by itself
 *  (styles.css, `--box-lines`). */
export const HEADER_LINES = 4

/** What the agent pill says: the model (or the agent), then effort and Auto-approve: "Opus 5.6" and "High · Auto". */
export function pillWords(engine: string, options: ConfigOption[], selected: (o: ConfigOption) => string | null | undefined, autoApprove: boolean): [main: string, rest: string] {
  const named = (category: string) => { const o = options.find((x) => x.category === category); return o && nameOf(o, selected(o)) }
  return [named('model') ?? engine, [named('thought_level'), autoApprove && 'Auto'].filter(Boolean).join(' · ')]
}

export const contextTone = (fraction: number) => (fraction >= 0.9 ? 'hot' : fraction >= 0.7 ? 'warm' : '')

/** The agent with its settings (or what it does now), in the box's row: opens and closes the bottom panel. */
export function AgentPill({ look, face, main, rest, context, busy, open, label, onClick }: {
  look: Look; face: FaceState; main: string; rest: string
  /** How full the agent's context is (the ring round its face), when known. */
  context?: number | null
  busy?: boolean; open: boolean; label: string; onClick: () => void
}) {
  return (
    // While its panel is open a press outside closes that (Popover): not one on the pill, whose click does.
    <button type="button" className={cx('agent-pill', open && 'open')} aria-expanded={open} aria-label={label} title={label}
      onPointerDown={(e) => open && e.stopPropagation()} onClick={onClick}>
      <span className="agent-pill-face">
        {context != null && (
          <svg viewBox="0 0 36 36" aria-hidden>
            <circle cx={18} cy={18} r={16.5} className="ring-track" />
            <circle cx={18} cy={18} r={16.5} className={cx('ring-fill', contextTone(context))} strokeDasharray={`${context * 103.7} 103.7`} />
          </svg>
        )}
        <CrewFace look={look} state={face} size={24} />
      </span>
      <span className={cx('ellipsis', busy && 'shimmer')}>{main}{rest && <span className="muted"> · {rest}</span>}</span>
    </button>
  )
}

const DRAG = 24

/** The top of a grown box: a handle, the title and its buttons. Dragging it up or down changes the box's size. */
export function BoxHeader({ title, full, extra, onSize }: { title: string; full: boolean; extra?: ReactNode; onSize: (to: BoxSize) => void }) {
  const from = useRef<number | null>(null)
  const down = (e: PointerEvent<HTMLDivElement>) => {
    if ((e.target as Element).closest('button') || e.button !== 0) return
    from.current = e.clientY
    e.currentTarget.setPointerCapture(e.pointerId)
  }
  const up = (e: PointerEvent) => {
    const moved = from.current === null ? 0 : e.clientY - from.current
    from.current = null
    if (moved < -DRAG && !full) onSize('full')
    else if (moved > DRAG) onSize(full ? 'auto' : 'mini')
  }
  return (
    <div className="box-head" onPointerDown={down} onPointerUp={up} onPointerCancel={() => { from.current = null }}>
      <span className="grow ellipsis">{title}</span>
      {extra}
      <IconButton label={full ? 'Smaller' : 'Full height'} onClick={() => onSize(full ? 'auto' : 'full')}>{full ? <ArrowsInSimple /> : <ArrowsOutSimple />}</IconButton>
      <IconButton label="Minimise your message" onClick={() => onSize('mini')}><CaretDown /></IconButton>
    </div>
  )
}

/** The message box folded away to read the chat: what waits in it, and a tap to go back to where the caret was. */
export function MiniBar({ words, extras, onOpen }: { words: string; extras: string[]; onOpen: () => void }) {
  const [about, end] = miniWords(words, extras)
  return (
    <button type="button" className="mini-bar" title="Go on writing" onClick={onOpen}>
      <PencilSimple weight="bold" className="primary-ink" />
      <span className="grow min0 col"><b className="ellipsis">{about}</b>{end && <span className="small muted ellipsis">{end}</span>}</span>
      <CaretUp />
    </button>
  )
}

/** The linked chats that do something now, over the message box (or, [quiet], as words in its header). */
export function LinkedPill({ linked, engines, quiet, onClick }: { linked: LinkedSummary; engines: EngineInfo[]; quiet?: boolean; onClick: () => void }) {
  return (
    <button type="button" className={cx('linked-pill', quiet ? 'quiet' : 'glass')} aria-label={`${linked.title}, ${linked.status}`} onClick={onClick}>
      <span className="linked-faces">
        {linked.chats.slice(0, quiet ? 1 : 3).map((l) => <CrewFace key={l.session.id} look={lookFor(l.session.engine, engines)} state={faceOf(l.session)} size={22} animate={false} />)}
      </span>
      {!quiet && <span className="ellipsis">{linked.title}</span>}
      <span className={cx('nowrap', linked.state === 'needs' ? 'needs-ink' : 'primary-ink')}>{!quiet && '· '}{linked.status}</span>
    </button>
  )
}
