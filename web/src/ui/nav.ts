/** The app's pages as addresses (/, /new, /chat/<id>, /routines[/<id>], /browser[/<tab id>], /settings[/chats|/usage]), with the browser's history. */
import { useSyncExternalStore } from 'react'

export type Route =
  | { page: 'home'; chat: string | null; compose?: boolean } // compose: the new task, a page of its own on a phone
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
  return { page: 'home', chat: null, compose: /^\/new\/?$/.test(path) }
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
  // Each step remembers the page it was opened from (goBack); a replaced one keeps its own.
  if (replace) history.replaceState(history.state, '', path)
  else history.pushState({ from: current }, '', path)
  current = path
  route = parse(path)
  listeners.forEach((f) => f())
}

/** Back to where this page was opened from (a list, a routine, another chat), or [fallback] when it was opened directly. */
export function goBack(fallback: string) {
  if (history.state?.from) history.back()
  else navigate(fallback, true)
}

export const useRoute = () =>
  useSyncExternalStore((f) => { listeners.add(f); return () => listeners.delete(f) }, () => route)
