/**
 * The task board's cards and board (server board.py) and how they read. The app has the same in `data/Board.kt`, with
 * the same test cases: keep the two alike.
 */
import type { FileRef } from './models'
import { plainRefs } from './refs.ts'

/** The stages, in the order of the computer's columns and the phone's chips. */
export const STAGES = ['backlog', 'assigned', 'progress', 'paused', 'review', 'done'] as const
export type Stage = (typeof STAGES)[number]
export const STAGE_TITLE: Record<Stage, string> = {
  backlog: 'Backlog', assigned: 'Assigned', progress: 'In progress', paused: 'Paused', review: 'Review', done: 'Done',
}
/** The phone's one list: what waits for the owner first, then what works, then what comes next. */
export const LIST_STAGES: Stage[] = ['review', 'progress', 'assigned', 'paused', 'backlog', 'done']

export interface CardNote { by: 'owner' | 'manager' | 'krewd' | string; text: string; at: string }

export interface BoardCard {
  ready?: boolean
  blocker?: { kind: string; id?: string; text: string } | null
  id: string
  title: string
  idea: string
  files?: FileRef[]
  prompt?: string | null
  /** none, own (the idea is the prompt), check (the manager wrote one, waiting for the owner's OK) or ok. */
  prompt_state?: string
  guessed?: string | null
  project?: string | null
  stage: Stage
  /** Only in progress: starting, running, background, needs, stopping. */
  state?: string | null
  line?: string | null
  position: number
  by_owner?: boolean
  urgent?: boolean
  need_ram?: number | null
  need_vram?: number | null
  minutes?: number | null
  /** Null: nobody planned it yet. */
  heavy?: boolean | null
  planned_at?: string | null
  thread?: CardNote[]
  /** The manager asked the owner something. */
  asks?: boolean
  progress?: number | null
  session_id?: string | null
  engine?: string | null
  /** Changes of the owner's that wait for the running heavy card. */
  parked?: boolean
  running_at?: string | null
  /** The chat whose agent added it, while that chat is there. */
  from_chat?: CardRef | null
  stage_at: string
  created_at?: string
  updated_at: string
}

export interface CardRef { id: string; title: string }
export interface Board {
  engine: string
  engine_name?: string
  /** Each agent's settings for the whole board. */
  picks?: Record<string, { config?: Record<string, string>; mode?: string | null; auto_approve?: boolean }>
  context_limit: { value: number; default: number; min: number; max: number; supported: boolean }
  wakes: boolean
  wakes_today: number
  /** The manager's own chat, once it has one. */
  session_id?: string | null
  status: 'working' | 'asleep' | string
  sweeping: boolean
  usage?: { used?: number; size?: number } | null
  swept_at?: string | null
  /** The one line at the top. */
  note?: string | null
  /** A card in progress that needs the owner: nothing else starts by itself. */
  blocked?: CardRef | null
  /** The heavy card that runs now. */
  heavy?: CardRef | null
  /** When a running card should end, and an assigned one start (ISO times by card id). */
  times?: Record<string, string>
  projects?: string[]
}

export interface BoardResources {
  ram_total: number; ram_used: number; gpu_total: number; gpu_used: number
  outside?: { chats: number; ram: number; vram: number }
}
export interface StartAnswer {
  started: boolean
  check?: { reason: string; text: string; minutes?: number | null; ahead_of?: string | null; can_wait?: boolean } | null
  card: BoardCard
}
export interface StopItem {
  session_id: string; card_id?: string | null; title: string; engine: string; ram: number; vram: number
  status: 'needs' | 'running' | 'idle' | string; line?: string | null; enough?: boolean
}
export interface StopList {
  fits: boolean; text?: string | null; items: StopItem[]; others: { name: string; ram: number; vram: number }[]
  suggest?: { session_id: string; why?: string | null } | null; thinking?: boolean
}

// As in the server's board.py.
const HEAVY_RAM = 3 * 2 ** 30
const HEAVY_VRAM = 1.5 * 2 ** 30

export const needsYou = (c: BoardCard) => c.state === 'needs'
export const toCheck = (c: BoardCard) => c.prompt_state === 'check'
/** The server starts it by itself once it is its turn. */
export const isReady = (c: BoardCard) => c.ready ?? (!!c.planned_at && !toCheck(c) && !c.asks)

/** "Heavy · GPU + RAM", "Light", or null while it is not planned. */
export function weightOf(c: BoardCard): string | null {
  if (c.heavy === null || c.heavy === undefined) return null
  if (!c.heavy) return 'Light'
  const on = [(c.need_vram ?? 0) >= HEAVY_VRAM && 'GPU', (c.need_ram ?? 0) >= HEAVY_RAM && 'RAM'].filter(Boolean).join(' + ')
  return on ? `Heavy · ${on}` : 'Heavy'
}

/** The cards of each stage in their order. */
export function cardsByStage(cards: BoardCard[]): Record<Stage, BoardCard[]> {
  const out = Object.fromEntries(STAGES.map((s) => [s, [] as BoardCard[]])) as Record<Stage, BoardCard[]>
  for (const c of cards) (out[c.stage] ?? out.backlog).push(c)
  for (const s of STAGES) out[s].sort((a, b) => a.position - b.position)
  return out
}

/** Where a card moved by hand lands on screen until the server says: before [before], at the end, or on top. */
export function positionIn(there: BoardCard[], stage: Stage, placed: boolean, before: string | null): number {
  const at = there.findIndex((c) => c.id === before)
  if (placed && at === 0) return there[0].position - 1
  if (placed && at > 0) return (there[at - 1].position + there[at].position) / 2
  if (placed || stage === 'assigned') return (there[there.length - 1]?.position ?? 0) + 1
  return (there[0]?.position ?? 0) - 1
}

const sizeNumber = (n: number) => { const gb = n / 2 ** 30; return gb >= 10 ? String(Math.round(gb)) : gb.toFixed(1).replace(/\.0$/, '') }
/** "4 GB", "0.6 GB", as the server and the manager say it. */
export const sizeWords = (n: number) => `${sizeNumber(n)} GB`
/** "14 of 16 GB". */
export const usedWords = (used: number, total: number) => `${sizeNumber(used)} of ${sizeNumber(total)} GB`

/** "40 min", "2 h", "1.5 h". */
export function minutesWords(minutes: number): string {
  const whole = Math.max(1, minutes)
  return whole < 90 ? `${whole} min` : `${(whole / 60).toFixed(1).replace(/\.0$/, '')} h`
}

/**
 * The words at a card's right: when a running one should end ("~40 min"), when an assigned one should start
 * ("in ~40 min", "new" before the manager has seen it), else null (the age of its stage shows).
 */
export function cardTime(c: BoardCard, times: Record<string, string> | undefined, now = Date.now()): string | null {
  const at = Date.parse(times?.[c.id] ?? '')
  const left = Number.isNaN(at) ? null : Math.ceil((at - now) / 60_000)
  if (c.stage === 'progress') return left !== null && left > 0 && !needsYou(c) ? `~${minutesWords(left)}` : null
  if (c.stage !== 'assigned') return null
  if (!c.planned_at && !c.asks) return 'new'
  if (left === null) return ''
  return left <= 1 ? 'next' : `in ~${minutesWords(left)}`
}

/** Where a card stands, in the chat that made it: the words, and whether they wait for the owner, work or are done. */
export function madeLine(c: BoardCard, times: Record<string, string> | undefined, now = Date.now()): { text: string; tone: '' | 'needs' | 'works' | 'done' } {
  switch (c.stage) {
    case 'assigned': {
      if (c.asks) return { text: 'Question for you', tone: 'needs' }
      if (toCheck(c)) return { text: 'Prompt to check', tone: 'needs' }
      const time = cardTime(c, times, now)
      return { text: `Assigned${time === 'new' ? ' · the next sweep plans it' : time === 'next' ? ' · next in line' : time ? ` · starts ${time}` : ''}`, tone: '' }
    }
    case 'progress':
      if (needsYou(c)) return { text: c.line?.trim() ? `Needs you: ${c.line.trim()}` : 'Needs you', tone: 'needs' }
      return { text: c.progress != null ? `In progress · ${c.progress}%` : 'In progress', tone: 'works' }
    case 'paused': return { text: 'Paused', tone: '' }
    case 'review': return { text: 'Ready for review', tone: 'works' }
    case 'done': return { text: 'Done', tone: 'done' }
    default: return { text: c.project ? `Backlog · ${c.project}` : 'Backlog', tone: '' }
  }
}

/** The cards a chat's agent added, first made first. */
export const madeIn = (cards: BoardCard[], chat: string | null | undefined): BoardCard[] =>
  (chat ? cards.filter((c) => c.from_chat?.id === chat).sort((a, b) => (a.created_at ?? '').localeCompare(b.created_at ?? '')) : [])

export function blockerAction(c: BoardCard) {
  switch (c.blocker?.kind) {
    case 'question': return 'Answer'
    case 'approval': return 'Review'
    case 'secret': case 'location': case 'phone': return 'Open request'
    case 'failure': case 'interrupted': return 'Recovery'
    default: return 'Open chat'
  }
}

export function blockerLabel(c: BoardCard) {
  switch (c.blocker?.kind) {
    case 'failure': case 'interrupted': return 'Stopped'
    case 'review': return 'Check progress'
    default: return 'Needs you'
  }
}

/** The line under a card's title. */
export function cardLine(c: BoardCard, blocked?: CardRef | null): string {
  if (needsYou(c) && c.blocker?.text) return c.blocker.text
  if (c.stage === 'assigned') {
    if (c.asks) return [...(c.thread ?? [])].reverse().find((n) => n.by === 'manager')?.text ?? 'The manager asked you something'
    if (toCheck(c)) return 'Check the prompt, then it can start'
    if (blocked && isReady(c)) return `Waits for “${blocked.title}”, which needs you`
  }
  if (c.line?.trim()) return c.line
  if (c.stage === 'assigned' && !c.planned_at) return 'Added after the last sweep'
  if (c.stage !== 'backlog' && c.stage !== 'assigned') return ''
  const idea = plainRefs(c.idea, c.files ?? [], []).split('\n').map((l) => l.trim()).filter(Boolean).join(' ')
  return idea === c.title ? '' : idea
}

/** "1", "2" for the cards that will start by themselves in this order, "?" for one the manager has not planned. */
export const placeOf = (c: BoardCard, assigned: BoardCard[]) =>
  (c.planned_at ? String(assigned.filter((x) => x.planned_at).findIndex((x) => x.id === c.id) + 1) : '?')

/** What a card may be moved to by hand (Paused and Review need a chat to go on in). */
export const stagesFor = (c: BoardCard): Stage[] =>
  STAGES.filter((s) => s !== c.stage && (!!c.session_id || (s !== 'paused' && s !== 'review')))

/** "About 25 min, 3 GB of RAM and 2 GB on the GPU". */
export function planWords(c: BoardCard): string {
  const memory = [c.need_ram && `${sizeWords(c.need_ram)} of RAM`, c.need_vram && `${sizeWords(c.need_vram)} on the GPU`].filter(Boolean).join(' and ')
  const words = [c.minutes && `about ${minutesWords(c.minutes)}`, memory || 'almost no memory'].filter(Boolean).join(', ')
  return words[0].toUpperCase() + words.slice(1)
}

/** "2 chats outside the board use 3 GB and 1 GB on the GPU", or null when there are none. */
export function outsideWords(r: BoardResources): string | null {
  const o = r.outside
  if (!o?.chats) return null
  const gpu = o.vram >= 100 * 2 ** 20 ? ` and ${sizeWords(o.vram)} on the GPU` : ''
  return `${o.chats === 1 ? '1 chat outside the board uses' : `${o.chats} chats outside the board use`} ${sizeWords(o.ram)}${gpu}`
}

/** A running heavy card that changes to [card] would wait for, or null when they go at once. */
export const heavyBefore = (board: Board | null, card: BoardCard | undefined): CardRef | null =>
  !card || card.stage === 'progress' || card.heavy === false || board?.heavy?.id === card.id ? null : board?.heavy ?? null
