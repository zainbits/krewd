/** The app's pages as addresses (/, /chat/<id>, /routines[/<id>], /browser[/<tab id>], /settings[/chats|/usage]), with the browser's history. */
import { useSyncExternalStore } from 'react'

export type Route =
  | { page: 'home'; chat: string | null }
  | { page: 'routines'; routine: string | null }
  | { page: 'browser'; tab: string | null }
  | { page: 'settings'; sub: 'chats' | 'usage' | null }

export function parse(path: string): Route {
  const chat = /^\/chat\/([0-9a-f-]{36})\/?$/i.exec(path)
  if (chat) return { page: 'home', chat: chat[1].toLowerCase() }
  const routine = /^\/routines(?:\/([0-9a-f-]{36}))?\/?$/i.exec(path)
  if (routine) return { page: 'routines', routine: routine[1]?.toLowerCase() ?? null }
  const browser = /^\/browser(?:\/([0-9A-Za-z_-]{1,64}))?\/?$/.exec(path)
  if (browser) return { page: 'browser', tab: browser[1] ?? null }
  const settings = /^\/settings(?:\/(chats|usage))?\/?$/.exec(path)
  if (settings) return { page: 'settings', sub: settings[1] === 'chats' || settings[1] === 'usage' ? settings[1] : null }
  return { page: 'home', chat: null }
}

const listeners = new Set<() => void>()
let current = location.pathname
let route = parse(current)
window.addEventListener('popstate', () => {
  current = location.pathname
  route = parse(current)
  listeners.forEach((f) => f())
})

export function navigate(path: string, replace = false) {
  if (path === current) return
  if (replace) history.replaceState(null, '', path)
  else history.pushState(null, '', path)
  current = path
  route = parse(path)
  listeners.forEach((f) => f())
}

export const useRoute = () =>
  useSyncExternalStore((f) => { listeners.add(f); return () => listeners.delete(f) }, () => route)
