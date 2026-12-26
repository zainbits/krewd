/**
 * What floats over a chat's beginning: Back, its title (which opens This chat) and, for a chat started from another
 * one, the way to that. There is no top bar: they come in while the owner scrolls up, and stay away while they read on
 * or, on a phone, write. The app has the same in `ui/ChatFrame.kt`.
 */
import { useCallback, useRef, useState } from 'react'
import { ArrowLeft, X } from '@phosphor-icons/react'
import { cx } from './kit'

const SLOP = 10

/** Whether the pills show. [scrolled] is told of every scroll; [settled] of the chat moving by itself, which does not count. */
export function useChatTop(writing: boolean) {
  const [wanted, setWanted] = useState(true)
  const [atStart, setAtStart] = useState(true)
  const last = useRef({ top: 0, height: 0, view: 0, moved: 0 })
  const place = (el: HTMLElement) => Math.max(0, Math.min(el.scrollTop, el.scrollHeight - el.clientHeight)) // iOS pulls past the ends
  const base = (el: HTMLElement, moved: number) => {
    last.current = { top: place(el), height: el.scrollHeight, view: el.clientHeight, moved }
    setAtStart(last.current.top <= SLOP)
  }
  const settled = useCallback((el: HTMLElement) => base(el, 0), [])
  const scrolled = useCallback((el: HTMLElement) => {
    const l = last.current
    if (el.scrollHeight !== l.height || el.clientHeight !== l.view) return base(el, l.moved) // it grew under the finger
    const top = place(el)
    const by = top - l.top
    l.top = top
    l.moved = l.moved * by < 0 ? by : l.moved + by
    if (Math.abs(l.moved) > SLOP) setWanted(l.moved < 0)
    setAtStart(top <= SLOP)
  }, [])
  // Written in: gone until the owner scrolls up again.
  const [wrote, setWrote] = useState(writing)
  if (wrote !== writing) { setWrote(writing); if (writing) setWanted(false) }
  return { shown: !writing && (wanted || atStart), scrolled, settled, reset: useCallback(() => setWanted(true), []) }
}

export function ChatTop({ shown, title, parent, phone, panelOpen, onBack, onTitle, onParent }: {
  shown: boolean; title: string; parent: string | null; phone: boolean; panelOpen: boolean
  onBack: () => void; onTitle?: () => void; onParent: () => void
}) {
  return (
    <div className={cx('chat-top', !shown && 'away')}>
      <div className="chat-top-row">
        {phone && <button type="button" className="float-pill round glass" aria-label="Back" title="Back" onClick={onBack}><ArrowLeft /></button>}
        {/* An open panel closes on a press outside (Popover), which the title is not. */}
        <button type="button" className="float-pill chat-title glass" title="Chat options" disabled={!onTitle} onPointerDown={(e) => panelOpen && e.stopPropagation()} onClick={onTitle}><span className="ellipsis">{title}</span></button>
        <span className="grow" />
        {!phone && <button type="button" className="float-pill round glass" aria-label="Close (back to the new task)" title="Close (back to the new task)" onClick={onBack}><X /></button>}
      </div>
      {parent && <button type="button" className="float-pill parent-pill glass" title="The chat this one was started from" onClick={onParent}><span className="ellipsis">↑ {parent}</span></button>}
    </div>
  )
}
