/**
 * The layout. Desktop: the rail, the Krewd list (or routines), and the open chat or new task in the middle. Phone: one
 * page at a time, with the rail as a bar at the bottom; a chat, the new task, a routine or a live tab covers it, and
 * the list under it stays as it was (its scroll place too).
 */
import { useEffect, useState } from 'react'
import { store, useStore } from '../lib/store'
import { applyTheme } from '../lib/theme'
import { usePhone } from '../lib/device'
import { isMod } from '../lib/shortcuts'
import { BrowserPage } from './BrowserPage'
import { Chat } from './Chat'
import { ChatFiles } from './ChatFiles'
import { Home } from './Home'
import { Lightbox } from './Lightbox'
import { DiffViewerHost } from './Diff'
import { NewTask, askWith } from './NewTask'
import { Pairing } from './Pairing'
import { Palette } from './Palette'
import { PreviewHost } from './Preview'
import { ConnPill } from './ConnPill'
import { Rail, connectionText } from './Rail'
import { RoutineList, RoutinePage } from './Routines'
import { Settings, useThemeChoice } from './Settings'
import { ChatsStorage } from './ChatsStorage'
import { Board } from './Board'
import { BoardDialogs } from './BoardDialogs'
import { CardPage } from './CardPage'
import { ProjectDialogs } from './Projects'
import { PlanUsage } from './PlanUsage'
import { useRoute } from './nav'
import { CrewFace } from './CrewFace'
import { TapHost } from './TapHost'
import { Button } from './kit'

function Toasts() {
  const toasts = useStore((s) => s.toasts)
  return (
    <div className="toasts" aria-live="polite">
      {toasts.map((t) => (
        <div key={t.id} className={`toast${t.error ? ' error' : ''}`}>
          <span className="grow">{t.text}</span>
          {t.action && <Button variant="text" onClick={() => { t.action!.run(); store.dismissToast(t.id) }}>{t.action.label}</Button>}
        </div>
      ))}
    </div>
  )
}

export function App() {
  const phase = useStore((s) => s.phase)
  const route = useRoute()
  const prefs = useStore((s) => s.prefs)
  const choice = useThemeChoice()
  const approvals = useStore((s) => s.approvals)
  const needs = useStore((s) => s.needs)
  const proposals = useStore((s) => s.proposals)
  const secrets = useStore((s) => s.secrets)
  const asks = useStore((s) => s.asks)
  const [palette, setPalette] = useState(false)
  const phone = usePhone()

  // Colours: the phone's when shared, else the picked seed; light or dark with the system unless picked.
  useEffect(() => {
    applyTheme(choice, prefs.theme_scheme)
    const media = matchMedia('(prefers-color-scheme: dark)')
    const on = () => applyTheme(choice, prefs.theme_scheme)
    media.addEventListener('change', on)
    return () => media.removeEventListener('change', on)
  }, [choice, prefs.theme_scheme])

  // No notifications: the tab's title counts what needs you.
  const now = Date.now()
  const count = approvals.length + proposals.length + secrets.length + asks.length + needs.filter((n) => !n.snoozed_until || Date.parse(n.snoozed_until) <= now).length
  useEffect(() => { document.title = count > 0 ? `(${count}) Krewd` : 'Krewd' }, [count])

  useEffect(() => { store.openChat(route.page === 'home' ? route.chat : null) }, [route])

  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      const mod = isMod(e)
      if (mod && e.key.toLowerCase() === 'k') { e.preventDefault(); setPalette((p) => !p) }
      if (mod && e.shiftKey && e.key.toLowerCase() === 'o') { e.preventDefault(); askWith(null) }
    }
    const back = () => { if (document.visibilityState === 'visible') { store.kick('visible'); store.refreshPrefs() } }
    // The network came or went: the live connection may be on a route that is gone, so connect again.
    const network = () => store.kick('network')
    window.addEventListener('keydown', key)
    document.addEventListener('visibilitychange', back)
    window.addEventListener('online', network)
    window.addEventListener('offline', network)
    return () => {
      window.removeEventListener('keydown', key); document.removeEventListener('visibilitychange', back)
      window.removeEventListener('online', network); window.removeEventListener('offline', network)
    }
  }, [])

  if (phase === 'unpaired') return <><Pairing /><TapHost /><Toasts /></>
  if (phase === 'loading') {
    return (
      <div className="splash">
        <CrewFace look={{ body: 'square', color: '#8fd9c0' }} state="thinking" size={72} />
        <p className="muted">{connectionText(store.state.connection)}</p>
      </div>
    )
  }

  const twoColumn = route.page === 'home' || route.page === 'routines'
  // On a phone: a page over the lists and the bar (Settings' own pages keep the bar, they have a back button).
  const over = route.page === 'home' ? !!route.chat || !!route.compose : route.page === 'routines' ? !!route.routine : route.page === 'board' ? !!route.card : route.page === 'browser' && !!route.tab
  // The new task is a sheet there: the list stays in sight behind it.
  const sheet = phone && route.page === 'home' && !!route.compose && !route.chat
  return (
    <div className={`app${twoColumn ? '' : ' one-column'}${phone && over ? ' over' : ''}${sheet ? ' sheet' : ''}`}>
      <Rail route={route} needs={count} />
      {route.page === 'home' && <aside className="list-pane"><Home openChat={route.chat} /></aside>}
      {route.page === 'routines' && <aside className="list-pane"><RoutineList open={route.routine} /></aside>}
      {(!phone || over || !twoColumn) && <main className="main-pane">
        {route.page === 'home' && (route.chat ? route.files ? <ChatFiles key={route.chat} id={route.chat} /> : <Chat id={route.chat} /> : <NewTask />)}
        {route.page === 'routines' && (route.routine ? <RoutinePage id={route.routine} /> : <div className="center-empty muted">Pick a routine to see its schedule, instructions and runs.</div>)}
        {route.page === 'board' && (route.card ? <CardPage id={route.card} /> : <Board />)}
        {route.page === 'browser' && <BrowserPage tab={route.tab} />}
        {route.page === 'settings' && (route.sub === 'chats' ? <ChatsStorage /> : route.sub === 'usage' ? <PlanUsage /> : <Settings />)}
      </main>}
      {palette && <Palette onClose={() => setPalette(false)} />}
      <BoardDialogs />
      <ProjectDialogs />
      <Lightbox />
      <DiffViewerHost />
      <PreviewHost />
      <TapHost />
      <ConnPill />
      <Toasts />
    </div>
  )
}
