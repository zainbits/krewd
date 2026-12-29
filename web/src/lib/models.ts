/** What the Krewd server sends (docs/api.md), as the web app reads it. Fields the app does not use are left out. */

export interface ConfigChoice { value: string; name: string; description?: string | null; group?: string | null }
export interface ConfigOption {
  id: string
  name: string
  description?: string | null
  category?: string | null
  type?: string
  current?: string | null
  options: ConfigChoice[]
}
export interface AgentCommand { name: string; description?: string | null; hint?: string | null }
export interface ModeInfo { id: string; name: string; description?: string | null }

export interface EngineInfo {
  id: string
  name: string
  default?: boolean
  agent?: { name?: string; title?: string; version?: string } | null
  config_options?: ConfigOption[]
  modes?: { availableModes?: ModeInfo[]; currentModeId?: string } | null
  steering?: boolean
  commands?: AgentCommand[]
  profile?: string | null
  problem?: string | null
}

export interface BrowserTabRef { id: string; url?: string; title?: string }

/**
 * The tab a chat's picture-in-picture shows: set while a turn uses the browser and after it (paused), until it folds
 * (a minute of agent work without the browser) or the tab closes, goes blank or goes to another chat. `live`: the
 * running turn is using it now. `key` changes with each turn that browses; the owner's close holds for one key.
 */
export interface BrowserView { tab: string; url?: string; title?: string; live?: boolean; key: string }

export interface Session {
  id: string
  engine: string
  title: string
  status: 'idle' | 'running' | 'waiting' | 'error' | string
  mode?: string | null
  modes?: { availableModes?: ModeInfo[]; currentModeId?: string } | null
  auto_approve?: boolean
  usage?: { used?: number; size?: number } | null
  last_text?: string
  pinned?: boolean
  archived?: boolean
  pending_approvals?: number
  actions?: { id: string; kind: string; text: string }[]
  browser_tab?: BrowserTabRef | null
  /** The tab the chat's picture-in-picture shows, decided by the server (null: show nothing). */
  browser_view?: BrowserView | null
  routine_id?: string | null
  run_chat?: boolean
  compact?: string
  commands?: AgentCommand[]
  agent?: { name?: string; title?: string } | null
  config_options?: ConfigOption[]
  config?: Record<string, string> | null
  model_used?: string | null
  parent_id?: string | null
  parent_title?: string | null
  returns?: boolean
  kind?: string | null
  waiting_on?: string[]
  unread?: boolean
  /** The board card this chat belongs to (lib/board.ts). */
  card_id?: string | null
  /** Its project (lib/projects.ts): an id of the store's `projects`; one that is not there was deleted. */
  project_id?: string | null
  /** The board manager's own chat: opened from the board only, in no list. */
  manager?: boolean
  created_at: string
  updated_at: string
}

export interface KrewdEvent { seq: number; session_id: string; kind: string; payload: any; created_at: string }

export interface ApprovalOption { optionId: string; name: string; kind: string }
export interface Approval {
  id: string
  session_id: string
  tool?: { title?: string; kind?: string; input?: string; tool_call_id?: string; diffs?: import('./diff').FileDiff[] } | null
  options: ApprovalOption[]
  status: string
  decided_by?: string | null
}

export interface NeedItem {
  id: string
  key: string
  title: string
  source?: string
  link?: string | null
  due_at?: string | null
  level: string
  status: string
  snoozed_until?: string | null
  calendar_at?: string | null
  session_id?: string | null
  routine_id?: string | null
  created_by?: string
  created_at?: string
}

export interface Proposal {
  id: string
  session_id: string
  session_title?: string | null
  kind: 'new' | 'prompt' | string
  target_id?: string | null
  target_title?: string | null
  title: string
  text: string
  engine?: string | null
  returns?: boolean
  status: string
  result_id?: string | null
  created_at?: string
}

export interface SecretAsk {
  id: string
  session_id: string
  site?: string
  origin?: string
  title?: string
  reason?: string
  fields?: { name: string; label: string; kind: string }[]
  status: string
  expires_at?: string
  error?: string | null
  /** `krewd secret run`: the command the values go to (no page). */
  command?: string | null
  /** `krewd sudo`: an admin command Krewd runs with sudo once approved; `command` is exactly what runs. */
  sudo?: boolean
  /** What to read twice before approving an admin command (never a block). */
  warnings?: string[]
  /** The folder an admin command runs in. */
  cwd?: string | null
}

/** A question an agent asks the owner (`krewd ask`): a normal answer, kept in the chat. */
export interface Ask {
  id: string
  session_id: string
  question: string
  placeholder?: string
  multiline?: boolean
  status: string  // pending, answered, cancelled, expired
  answer?: string | null
  expires_at?: number
  /** "text" (typed answer), "location" (`krewd location`: the device's current position, shared with Share) or
   *  "phone" (`krewd phone start`: Allow on one of the owner's phones with phone control on). */
  kind?: 'text' | 'location' | 'phone'
  location?: SharedLocation | null
  /** A phone question: the phones whose Krewd phone control is on now; `busy` is the chat using one. */
  phones?: { id: string; name: string; busy?: string | null }[]
  phone?: string | null
}

export interface SharedLocation {
  latitude: number
  longitude: number
  accuracy?: number
  time?: number  // Unix seconds
  address?: string
  source?: 'phone' | 'browser'
  /** Sent by the phone itself (its Share location without asking setting), not by a tap. */
  auto?: boolean
}

export interface RoutineTrigger {
  id?: string; name: string; kind?: string; schedule?: string; schedule_text?: string; enabled?: boolean; next_run_at?: string | null
  max_attempts?: number; skip_runs?: number; attempt?: number | null; reason?: string | null; parent?: string | null
}
export interface Routine {
  id: string
  title: string
  instructions?: string
  triggers?: RoutineTrigger[]
  notes?: string
  schedule_text?: string
  session_id?: string | null
  engine?: string | null
  timezone?: string | null
  mode?: string | null
  config?: Record<string, string>
  auto_approve?: boolean
  alarm_on_fail?: boolean
  version?: number
  enabled: boolean
  next_run_at?: string | null
  next_live_at?: string | null
  upcoming?: { at: string; trigger?: string; skipped?: boolean }[]
  last_run?: { status?: string; finished_at?: string | null; summary?: string | null } | null
  session_status?: string | null
}

/** A one-time reminder (server `reminders.py`): Krewd notifies at once and, with `agent`, an agent follows up. */
export interface Reminder {
  id: string
  text: string
  due_at: string
  timezone: string
  agent: boolean
  instructions: string
  chats: { id: string; title?: string }[]
  engine: string
  source_session_id?: string | null
  created_by: 'owner' | 'agent'
  status: 'pending' | 'fired'
  fired_at?: string | null
  late: boolean
  agent_status?: 'queued' | 'running' | 'done' | 'error' | 'cancelled' | 'expired' | null
  session_id?: string | null
  summary?: string | null
}

/**
 * What a chat waits for (server `waits.py`): Krewd wakes it when that is over. `failed`: it was woken and its turn ended
 * with an error. `own`: the agent waits by itself (a background command), which ends when Krewd restarts.
 */
export interface Wait {
  id: string
  session_id: string
  title?: string | null
  what: string
  at?: string | null
  expect_at?: string | null
  status: 'waiting' | 'failed' | 'firing' | 'woken'
  recovery?: string | null
  waking?: boolean
  manager?: boolean
  detail?: string | null
  created_at: string
  own: boolean
}

export interface FileRef { name: string; path: string; size?: number; mime?: string }
export interface ChatRef { id: string; title?: string; relation?: string | null; archived?: boolean; engine?: string }

export const isBusy = (s: Session) => s.status === 'running' || s.status === 'waiting'
export const sideLabel = (s: Session) => (s.parent_id ? (s.returns ? 'Sub-agent' : 'Side') : null)
export const approvalAllows = (o: ApprovalOption) => o.kind.startsWith('allow')

/** Model first, then effort, then mode, then the rest in the agent's order. */
export function orderedOptions(options: ConfigOption[]): ConfigOption[] {
  const rank = (o: ConfigOption) => ({ model: 0, thought_level: 1, mode: 2 } as Record<string, number>)[o.category ?? ''] ?? 3
  return [...options].filter((o) => o.id && o.options?.length).sort((a, b) => rank(a) - rank(b))
}

export const nameOf = (o: ConfigOption | undefined, value?: string | null) =>
  o?.options.find((c) => c.value === value)?.name ?? value ?? undefined

/** "Opus 5.5 · High" for a title line. */
export function settingsSummary(options: ConfigOption[] | undefined): string {
  const list = options ?? []
  const model = list.find((o) => o.category === 'model')
  const effort = list.find((o) => o.category === 'thought_level')
  const parts = [nameOf(model, model?.current)]
  const e = nameOf(effort, effort?.current)
  if (e && e.toLowerCase() !== 'default') parts.push(e)
  return parts.filter(Boolean).join(' · ')
}

export const needSnoozed = (n: NeedItem, now: number) => !!n.snoozed_until && Date.parse(n.snoozed_until) > now

/** Due soonest first, then the newest. */
export function sortNeeds(list: NeedItem[]): NeedItem[] {
  return [...list].sort((a, b) => {
    const da = a.due_at ? Date.parse(a.due_at) : Infinity
    const db = b.due_at ? Date.parse(b.due_at) : Infinity
    if (da !== db) return da - db
    return Date.parse(b.created_at ?? '') - Date.parse(a.created_at ?? '')
  })
}

export function hostOf(url?: string | null): string {
  if (!url) return ''
  try {
    return new URL(url).host.replace(/^www\./, '')
  } catch {
    return url
  }
}

/** GET /api/agents: an agent's sign-in, and its context limit where it has one (Settings > Agents). */
export interface AgentStatus {
  engine: string
  name: string
  context_limit?: {
    value: number; default: number; min: number; max: number
    /** Claude's own settings file sets the limit, which wins (null inside: to nothing it can use). */
    override: { value: number | null } | null
    /** A turn still runs on the old limit. */
    waiting: boolean
  } | null
}
