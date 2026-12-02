/** The left rail: Krewd, Routines, Browser, Settings (the phone's nav bar), and the connection. */
import { ChatsCircle, Clock, Globe, SlidersHorizontal } from '@phosphor-icons/react'
import { useStore } from '../lib/store'
import { navigate, type Route } from './nav'
import { CrewFace } from './CrewFace'

export function ConnectionPill() {
  const c = useStore((s) => s.connection)
  const label = c.kind === 'online' ? 'Online' : c.kind === 'connecting' ? 'Connecting…' : 'Offline'
  return (
    <span className={`conn conn-${c.kind}`} title={c.kind === 'offline' ? c.reason : label}>
      <span className="dot" />{label}
    </span>
  )
}

export function Rail({ route, needs }: { route: Route; needs: number }) {
  const items = [
    { page: 'home', label: 'Krewd', icon: ChatsCircle, path: '/' },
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
