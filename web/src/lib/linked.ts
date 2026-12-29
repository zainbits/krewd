/**
 * The chats that belong to another one: its side sessions and sub-agents, and the chats it sent a message to and waits
 * for. The app has the same in `data/Linked.kt`: keep the two alike.
 */
import type { Session } from './models'

/** What a linked chat is doing for the chat it belongs to, most pressing first. */
export const LINK_STATES = ['needs', 'working', 'waiting', 'replied', 'quiet'] as const
export type LinkState = (typeof LINK_STATES)[number]
/** [child]: started from this chat; else it only owes it a reply. */
export interface LinkedChat { session: Session; state: LinkState; child: boolean }

/** The chats linked to [chat] (its parent left out), the ones doing something first, then the newest. */
export function linkedChats(chat: Session, sessions: Session[]): LinkedChat[] {
  const owes = (s: Session) => !!chat.waiting_on?.includes(s.id)
  return sessions
    .filter((s) => s.id !== chat.id && ((s.parent_id === chat.id && !s.archived) || (owes(s) && s.id !== chat.parent_id)))
    .map((s): LinkedChat => ({
      session: s,
      child: s.parent_id === chat.id,
      state: s.actions?.length || (s.pending_approvals ?? 0) > 0 || s.status === 'waiting' ? 'needs'
        : s.status === 'running' ? 'working' : owes(s) ? 'waiting' : s.unread ? 'replied' : 'quiet',
    }))
    .sort((a, b) => LINK_STATES.indexOf(a.state) - LINK_STATES.indexOf(b.state) || Date.parse(b.session.updated_at) - Date.parse(a.session.updated_at))
}

/** What the pill over the message box says about the linked chats that do something: [title], then [status]. */
export interface LinkedSummary { chats: LinkedChat[]; title: string; status: string; state: LinkState; /** Exactly one: its pill opens it. */ single: LinkedChat | null }

/** Null while every linked chat is quiet: then there is no pill, and they are listed under This chat only. */
export function linkedSummary(linked: LinkedChat[]): LinkedSummary | null {
  const active = linked.filter((l) => l.state !== 'quiet')
  const first = active[0]
  if (!first) return null
  const one = active.length === 1
  const same = active.filter((l) => l.state === first.state).length
  const status = {
    needs: one ? 'needs you' : same === 1 ? '1 needs you' : `${same} need you`,
    working: one ? 'working' : `${same} working`,
    waiting: one ? 'waiting' : `${same} waiting`,
    replied: one ? 'new reply' : same === 1 ? '1 new reply' : `${same} new replies`,
    quiet: '',
  }[first.state]
  const title = one ? first.session.title
    : active.every((l) => l.child && l.session.returns) ? `${active.length} sub-agents` : `${active.length} linked chats`
  return { chats: active, title, status, state: first.state, single: one ? first : null }
}
