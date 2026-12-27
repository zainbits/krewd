/** Ctrl+K (⌘K on a Mac): find a chat by its title or latest message (lib/search.ts), or jump to a page. */
import { useEffect, useMemo, useRef, useState } from 'react'
import { MagnifyingGlass } from '@phosphor-icons/react'
import { useStore } from '../lib/store'
import { shortAge } from '../lib/format'
import { findChats } from '../lib/search'
import { CrewFace, faceOf, lookFor } from './CrewFace'
import { navigate } from './nav'
import { askWith } from './NewTask'
import { Scrim } from './kit'

export function Palette({ onClose }: { onClose: () => void }) {
  const sessions = useStore((s) => s.sessions)
  const engines = useStore((s) => s.engines)
  const [q, setQ] = useState('')
  const [at, setAt] = useState(0)
  const input = useRef<HTMLInputElement>(null)
  useEffect(() => input.current?.focus(), [])
  const items = useMemo(() => {
    const words = q.toLowerCase().split(/\s+/).filter(Boolean)
    const pages = [
      { key: 'new', label: 'New task', run: () => askWith(null) },
      { key: 'board', label: 'Board', run: () => navigate('/board') },
      { key: 'routines', label: 'Routines', run: () => navigate('/routines') },
      { key: 'browser', label: 'Browser', run: () => navigate('/browser') },
      { key: 'settings', label: 'Settings', run: () => navigate('/settings') },
    ].filter((p) => words.every((w) => p.label.toLowerCase().includes(w)))
    const chats = findChats(q, sessions)
      .slice(0, 30)
      .map((s) => ({ key: s.id, label: s.title, session: s, run: () => navigate(`/chat/${s.id}`) }))
    return [...chats, ...pages] as { key: string; label: string; session?: (typeof sessions)[number]; run: () => void }[]
  }, [q, sessions])
  const go = (i: number) => { items[i]?.run(); onClose() }
  return (
    <Scrim top onClose={onClose}>
      <div className="palette" role="dialog" aria-label="Find" onClick={(e) => e.stopPropagation()}>
        <div className="palette-input">
          <MagnifyingGlass />
          <input
            ref={input} value={q} placeholder="Find a chat or a page…"
            onChange={(e) => { setQ(e.target.value); setAt(0) }}
            onKeyDown={(e) => {
              if (e.key === 'ArrowDown') { e.preventDefault(); setAt((a) => Math.min(items.length - 1, a + 1)) }
              if (e.key === 'ArrowUp') { e.preventDefault(); setAt((a) => Math.max(0, a - 1)) }
              if (e.key === 'Enter') { e.preventDefault(); go(at) }
              if (e.key === 'Escape') onClose()
            }}
          />
        </div>
        <div className="palette-list">
          {items.map((it, i) => (
            <button key={it.key} className={i === at ? 'on' : ''} onMouseEnter={() => setAt(i)} onClick={() => go(i)}>
              {it.session ? <CrewFace look={lookFor(it.session.engine, engines)} state={faceOf(it.session)} size={20} animate={false} /> : <span className="palette-page">›</span>}
              <span className="grow ellipsis">{it.label}</span>
              {it.session && <span className="small muted">{shortAge(it.session.updated_at)}</span>}
            </button>
          ))}
          {items.length === 0 && <div className="muted small pad">Nothing matches.</div>}
        </div>
      </div>
    </Scrim>
  )
}
