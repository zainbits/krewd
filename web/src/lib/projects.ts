/**
 * How Home groups the chats: Pinned and the projects are one group of rows that open, between Unread and Today, and
 * every chat shows in one place only. The app has the same in `data/Projects.kt`, with the same test cases: keep the
 * two alike.
 */
import type { Session } from './models'

/** One list for the chats and the board's cards (server projects.py), the one used last first. */
export interface Project { id: string; name: string }

/** The key of Pinned among the open rows; a project's is its id. */
export const PINNED = '*pinned'
/** Chats an opened row shows before "Show N more". */
export const SHOWN = 5

export interface HomeProject extends Project {
  /** Those listed in it: its pinned chats first, then newest first. */
  chats: Session[]
  /** Its chats that show further up instead, in the order they stand there: needing the owner, working, unread. */
  above: Session[]
  working: number
  unread: number
}

export interface HomeGroups {
  working: Session[]
  unread: Session[]
  pinned: Session[]
  projects: HomeProject[]
  today: Session[]
  earlier: Session[]
}

const at = (s: Session) => Date.parse(s.updated_at) || 0
const newest = (list: Session[]) => [...list].sort((a, b) => at(b) - at(a))
const busy = (s: Session) => s.status === 'running' || s.status === 'waiting'

/** The project a chat is in; null when it has none, or one that was deleted. */
export const projectOf = (s: Session, projects: Project[] | null) => projects?.find((p) => p.id === s.project_id) ?? null

/** A routine's run has none (its next run may delete it), nor has the board manager's chat; null: an older server. */
export const canHaveProject = (s: Session, projects: Project[] | null) => !!projects && !s.run_chat && !s.manager

/**
 * [sessions]: every chat of the list. [needing]: the chats shown under Needs you (an OK they wait for): in no list
 * here, but their project counts them as working. [today]: whether a time is today.
 */
export function homeGroups(sessions: Session[], needing: ReadonlySet<string>, projects: Project[] | null, today: (iso: string) => boolean): HomeGroups {
  const active = newest(sessions.filter((s) => !s.archived && !s.manager))
  const asks = active.filter((s) => needing.has(s.id))
  const working = active.filter((s) => busy(s) && !needing.has(s.id))
  const others = active.filter((s) => !busy(s) && !needing.has(s.id))
  const unread = others.filter((s) => s.unread)
  const rest = others.filter((s) => !s.unread)
  const loose = rest.filter((s) => !projectOf(s, projects))
  const rows = (projects ?? []).map((p): HomeProject => {
    const mine = (list: Session[]) => list.filter((s) => s.project_id === p.id)
    const chats = mine(rest)
    return {
      ...p,
      chats: [...chats.filter((s) => s.pinned), ...chats.filter((s) => !s.pinned)],
      above: [...mine(asks), ...mine(working), ...mine(unread)],
      working: mine(asks).length + mine(working).length,
      unread: mine(unread).length,
    }
  }).filter((p) => p.chats.length + p.above.length > 0)
  const latest = (p: HomeProject) => Math.max(...[...p.chats, ...p.above].map(at))
  return {
    working, unread,
    pinned: loose.filter((s) => s.pinned),
    projects: rows.sort((a, b) => latest(b) - latest(a)),
    today: loose.filter((s) => !s.pinned && today(s.updated_at)),
    earlier: loose.filter((s) => !s.pinned && !today(s.updated_at)),
  }
}

/** "1 working and 2 unread": what the line in an open project says of its chats further up. */
export const aboveWords = (p: HomeProject) => [p.working && `${p.working} working`, p.unread && `${p.unread} unread`].filter(Boolean).join(' and ')

const key = (name: string) => name.toLowerCase().replace(/\s+/g, '')
/** The project a typed name already is, whatever its capitals or spaces (the server decides it the same way). */
export const namedProject = (name: string, projects: Project[] | null) => projects?.find((p) => key(p.name) === key(name)) ?? null

/** Every project for the sheet, with how many chats it has: those on Home in their order there, then the others. */
export function projectChoices(sessions: Session[], projects: Project[] | null): { project: Project; count: number }[] {
  const home = homeGroups(sessions, new Set(), projects, () => true).projects
  return [
    ...home.map((p) => ({ project: { id: p.id, name: p.name }, count: p.chats.length + p.above.length })),
    ...(projects ?? []).filter((p) => !home.some((h) => h.id === p.id)).map((project) => ({ project, count: 0 })),
  ]
}
