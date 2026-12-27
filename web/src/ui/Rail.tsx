/** The left rail (on a phone, the bar at the bottom): Krewd, Board, Routines, Browser, Settings (the phone's nav bar), and the connection. */
import { ChatsCircle, Clock, Globe, Kanban, SlidersHorizontal } from '@phosphor-icons/react'
import { useStore, type Connection } from '../lib/store'
import { navigate, type Route } from './nav'
import { CrewFace } from './CrewFace'

export function ConnectionPill() {
  const c = useStore((s) => s.connection)
  const label = { online: 'Online', connecting: 'Connecting…', reconnecting: 'Reconnecting…', offline: 'Offline', nonetwork: 'No network' }[c.kind]
  return (
    <span className={`conn conn-${c.kind}`} title={connectionText(c)}>
      <span className="dot" />{label}
    </span>
  )
}

export function Rail({ route, needs }: { route: Route; needs: number }) {
  const items = [
    { page: 'home', label: 'Krewd', icon: ChatsCircle, path: '/' },
    { page: 'board', label: 'Board', icon: Kanban, path: '/board' },
    { page: 'routines', label: 'Routines', icon: Clock, path: '/routines' },
    { page: 'browser', label: 'Browser', icon: Globe, path: '/browser' },
    { page: 'settings', label: 'Settings', icon: SlidersHorizontal, path: '/settings' },
  ] as const
  return (
    <nav className="rail" aria-label="Krewd">
      <button className="rail-logo" onClick={() => navigate('/')} title="Krewd">
        <CrewFace look={{ body: 'square', color: 'var(--primary)' }} state={needs > 0 ? 'needs' : 'idle'} size={34} label="Krewd" />
      </button>
      {items.map(({ page, label, icon: Icon, path }) => {
        const on = route.page === page
        return (
          <button key={page} className={`rail-item${on ? ' on' : ''}`} onClick={() => navigate(path)} aria-current={on ? 'page' : undefined}>
            <span className="rail-pill"><Icon weight={on ? 'fill' : 'regular'} size={22} />{page === 'home' && needs > 0 && <span className="badge">{needs}</span>}</span>
            <span className="rail-label">{label}</span>
          </button>
        )
      })}
    </nav>
  )
}

/** The connection in words, for a tooltip or the loading screen. */
export function connectionText(c: Connection): string {
  switch (c.kind) {
    case 'online': return 'Connected to Krewd'
    case 'connecting': return 'Connecting to Krewd…'
    case 'reconnecting': return c.reason ? `Reconnecting… (${c.reason})` : 'Reconnecting…'
    case 'nonetwork': return 'This device has no network. Krewd connects again when it is back.'
    case 'offline': return `Cannot reach Krewd: ${c.reason}. Trying again…`
  }
}
