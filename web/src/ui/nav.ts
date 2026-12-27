/** The app's pages as addresses (/, /new, /chat/<id>[/files], /board[/<card id>], /routines[/<id>], /browser[/<tab id>], /settings[/chats|/usage]), with the browser's history. */
import { useSyncExternalStore } from 'react'

export type Route =
  | { page: 'home'; chat: string | null; files?: boolean; compose?: boolean } // files: the chat's files; compose: the new task, a page of its own on a phone
  | { page: 'board'; card: string | null }
  | { page: 'routines'; routine: string | null }
  | { page: 'browser'; tab: string | null }
  | { page: 'settings'; sub: 'chats' | 'usage' | null }

export function parse(path: string): Route {
  const chat = /^\/chat\/([0-9a-f-]{36})(\/files)?\/?$/i.exec(path)
  if (chat) return { page: 'home', chat: chat[1].toLowerCase(), files: !!chat[2] }
  const board = /^\/board(?:\/([0-9a-f-]{36}))?\/?$/i.exec(path)
  if (board) return { page: 'board', card: board[1]?.toLowerCase() ?? null }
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
/**
 * Something open over the page (a phone's bottom panel) is a step of its own in the history, so Back takes it away
 * before it leaves the page. Closed another way, its step stays (going back by itself could put the keyboard away) and
 * is skipped by the next Back. [onBack] closes it; null: closed, or none.
 */
let onBack: (() => void) | null = null
const onLayerStep = () => !!history.state?.layer
export function openLayer(close: () => void) {
  if (!onLayerStep()) history.pushState({ ...history.state, layer: true }, '', current)
  onBack = close
  wasLayerStep = true
}
export const closeLayer = () => { onBack = null }

let wasLayerStep = onLayerStep()
window.addEventListener('popstate', () => {
  const close = onBack
  const skip = wasLayerStep && !close && !onLayerStep() && location.pathname === current
  onBack = null
  wasLayerStep = onLayerStep()
  if (skip) { history.back(); return }
  close?.()
  if (location.pathname === current) return
  current = location.pathname
  route = parse(current)
  listeners.forEach((f) => f())
})

export function navigate(path: string, replace = false) {
  if (path === current) return
  // Each step remembers the page it was opened from (goBack); a replaced one keeps its own. A layer's step becomes the
  // new page's.
  if (onLayerStep()) history.replaceState({ from: replace ? history.state.from : current }, '', path)
  else if (replace) history.replaceState(history.state, '', path)
  else history.pushState({ from: current }, '', path)
  onBack = null
  wasLayerStep = false
  current = path
  route = parse(path)
  listeners.forEach((f) => f())
}

/** Back to where this page was opened from (a list, a routine, another chat), or [fallback] when it was opened directly. */
export function goBack(fallback: string) {
  onBack = null
  if (history.state?.from) history.go(onLayerStep() ? -2 : -1)
  else navigate(fallback, true)
}

export const useRoute = () =>
  useSyncExternalStore((f) => { listeners.add(f); return () => listeners.delete(f) }, () => route)
