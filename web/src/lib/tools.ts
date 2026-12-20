/**
 * How the agent's tool calls read (the app's ToolCard.kt and PhoneSteps.kt): each call's kind, its one line, a
 * run's summary, how long it took and the line that says what went wrong.
 */
import type { ToolItem } from './timeline'

export type ToolKind = 'shell' | 'read' | 'edit' | 'search' | 'web' | 'think' | 'other' | 'work' | 'files' | 'phoneRead' | 'phoneShot' | 'phone'

export const isPhoneKind = (k: ToolKind) => k === 'phoneRead' || k === 'phoneShot' || k === 'phone'

/** What a tool call shows: a shell command with its console output, or a few labelled fields. */
export interface ToolView { kind: ToolKind; command: string | null; description: string | null; fields: [string, string][]; output: string | null }

// --- Phone control steps (`krewd phone ...`, the server's phone.py) ---

type PhoneStepKind = 'read' | 'shot' | 'act'
const PHONE = /(?:^|[\s;&|(])krewd\s+phone\s+([a-z]+)([^\n;&|]*)/g

/** The `krewd phone` sub-command and its arguments in a shell command, or null when it is not one. */
function phoneCommand(command: string | null | undefined): [string, string] | null {
  if (!command || !command.includes('krewd') || !command.includes('phone')) return null
  const m = new RegExp(PHONE.source).exec(command)
  return m ? [m[1], m[2].trim()] : null
}

/**
 * A step's kind from every `krewd phone` command in it (agents chain them: `tap 5; wait; screen`): a screenshot
 * anywhere makes it a screenshot, so one is never shown as a read; only reads make it a read; else an action.
 */
function phoneKind(command: string | null | undefined): PhoneStepKind | null {
  if (!command || !command.includes('krewd') || !command.includes('phone')) return null
  const subs = [...command.matchAll(PHONE)].map((m) => m[1])
  if (!subs.length) return null
  if (subs.includes('shot')) return 'shot'
  return subs.every((s) => s === 'screen') ? 'read' : 'act'
}

const PHONE_KINDS: Record<PhoneStepKind, ToolKind> = { read: 'phoneRead', shot: 'phoneShot', act: 'phone' }

const arg = (rest: string) => rest.split(/\s+/).find((w) => w.trim() && !w.startsWith('-')) ?? ''
const unquote = (t: string) => t.trim().replace(/^"(.*)"$/s, '$1').replace(/^'(.*)'$/s, '$1')
const at = (rest: string) => { const r = rest.trim(); return r.includes(' ') ? `at ${r}` : `[${r}]` }

/**
 * A phone step's line: what the phone said it did ("Tapped [5] Item "Mom""), else what was asked ("Tap [5]"); a
 * screen read names the app and how much it saw ("Read screen · WhatsApp · 18 elements").
 */
function phoneLine(command: string, output: string | null | undefined, ok: boolean): string {
  const pc = phoneCommand(command)
  if (!pc) return command
  const [sub, rest] = pc
  if (sub !== 'shot' && phoneKind(command) === 'shot') return 'Screenshot · with other phone steps'
  const first = output?.trim().split('\n')[0]?.trim() || null
  switch (sub) {
    case 'screen': {
      const changes = rest.includes('--changes')
      let seen: string | null = null
      if (first && ok && first.startsWith('Screen: ')) {
        const parts = first.slice('Screen: '.length).split(' · ')
        const app = parts[0]?.split(' (')[0].trim()
        seen = [app, parts[1]].filter(Boolean).join(' · ')
      }
      return ['Read screen', seen, changes ? 'changes only' : null].filter(Boolean).join(' · ')
    }
    case 'shot': return 'Screenshot'
    case 'start': return 'Ask to use the phone'
    case 'stop': return 'Stop using the phone'
    case 'status': return 'Phone status'
  }
  if (first && ok) return first
  switch (sub) {
    case 'tap': return `Tap ${at(rest)}`
    case 'long': return `Long-press ${at(rest)}`
    case 'type': { const m = /--into\s+(\d+)/.exec(rest); return m ? `Type into [${m[1]}]` : 'Type' }
    case 'scroll': return `Scroll ${arg(rest)}`
    case 'swipe': return 'Swipe'
    case 'open': return `Open ${unquote(rest.split(' --')[0])}`
    case 'apps': return 'List apps'
    case 'wait': return 'Wait for the screen'
    case 'back': return 'Back'
    case 'home': return 'Home'
    case 'recents': return 'Recent apps'
    case 'notifications': return 'Notifications'
    case 'enter': return 'Keyboard action key'
    default: return `Phone ${sub}`
  }
}

// --- One call ---

/** A `krewd phone` step's kind, checked by a plain search first (a closed row counts hundreds of calls). */
function phoneKindOf(item: ToolItem): ToolKind | null {
  if (!item.input?.includes('krewd phone') && !item.title.includes('krewd phone')) return null
  let command: string | null = null
  try { const c = item.input ? JSON.parse(item.input)?.command : null; command = typeof c === 'string' && c.trim() ? c : null } catch { /* not JSON */ }
  const k = phoneKind(command ?? item.title)
  return k ? PHONE_KINDS[k] : null
}

/** The kind of a call without reading its input as JSON. */
export function quickKind(item: ToolItem): ToolKind {
  const phone = phoneKindOf(item)
  if (phone) return phone
  switch (item.kind) {
    case 'execute': return 'shell'
    case 'read': return 'read'
    case 'edit': case 'delete': case 'move': return 'edit'
    case 'search': return 'search'
    case 'fetch': return 'web'
    case 'think': return 'think'
    default: return item.input?.includes('"command"') ? 'shell' : 'other'
  }
}

const FENCE = /^```[\w+-]*\n([\s\S]*?)\n?```\s*$/

/** Output the agent wrapped in a ```console fence is shown as plain console text. */
export function unfence(text: string): string {
  const t = text.replace(/^[\r\n]+|[\r\n]+$/g, '')
  const m = FENCE.exec(t)
  return (m ? m[1] : t).trimEnd()
}

const display = (v: unknown): string => {
  if (v === null || v === undefined) return ''
  if (Array.isArray(v)) return v.map(String).join(' ')
  if (typeof v === 'string') return v
  return typeof v === 'object' ? JSON.stringify(v, null, 2) : String(v)
}

const views = new WeakMap<ToolItem, ToolView>()

/** All of a call, read once per version of it (items are replaced, never changed, when an event updates them). */
export function toolView(item: ToolItem): ToolView {
  const hit = views.get(item)
  if (hit) return hit
  let json: Record<string, unknown> | null = null
  try {
    const parsed = item.input ? JSON.parse(item.input) : null
    json = parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : null
  } catch { /* not JSON */ }
  const kind = item.kind
  const cmd = json ? display(json.command) : ''
  const command = (cmd.trim() && (kind === 'execute' || !kind || kind === 'other') ? cmd : null) ?? (kind === 'execute' && !json ? item.title : null)
  const shell = command !== null || kind === 'execute'
  const hidden = new Set(['command', 'description', 'timeout'])
  const fields: [string, string][] = json
    ? Object.entries(json).filter(([k]) => !shell || !hidden.has(k)).map(([k, v]) => [k, display(v)] as [string, string]).filter(([, v]) => v.trim() !== '')
    : shell || !item.input ? [] : [['input', item.input]]
  const out = item.output ? unfence(item.output) : ''
  const phone = shell ? phoneKind(command ?? item.title) : null
  const quick = quickKind(item)
  const view: ToolView = {
    kind: phone ? PHONE_KINDS[phone] : shell ? 'shell' : quick === 'shell' || isPhoneKind(quick) ? 'other' : quick,
    command: shell ? command ?? item.title : null,
    description: json && display(json.description).trim() ? display(json.description) : null,
    fields,
    output: out.trim() ? out : null,
  }
  views.set(item, view)
  return view
}

/** One line for a step: what the agent said it is doing (Claude Code describes its commands), else the command or
 *  title. `mono`: the line is a command. */
export function stepLine(item: ToolItem, view: ToolView): { line: string; mono: boolean } {
  if (view.command && isPhoneKind(view.kind)) return { line: phoneLine(view.command, item.output, item.status !== 'failed'), mono: false }
  if (view.description) return { line: view.description, mono: false }
  if (view.command) return { line: view.command.trim().split('\n')[0], mono: true }
  return { line: item.title.split('\n')[0] ?? '', mono: false }
}

// --- A run of calls ---

const SUMMARY: [ToolKind, string, string][] = [
  ['read', 'read', 'reads'], ['search', 'search', 'searches'], ['shell', 'command', 'commands'], ['web', 'web page', 'web pages'],
  ['edit', 'edit', 'edits'], ['think', 'note', 'notes'], ['other', 'tool', 'tools'], ['phoneRead', 'screen read', 'screen reads'],
  ['phoneShot', 'screenshot', 'screenshots'], ['phone', 'phone action', 'phone actions'],
]

/** A run's steps in words: "3 reads, 1 search, 2 commands". */
export function workSummary(kinds: ToolKind[]): string {
  const counts = new Map<ToolKind, number>()
  for (const k of kinds) counts.set(k, (counts.get(k) ?? 0) + 1)
  return SUMMARY.map(([k, one, many]) => { const n = counts.get(k) ?? 0; return n ? `${n} ${n === 1 ? one : many}` : null }).filter(Boolean).join(', ')
}

/** "0.8 s" is not worth a word; "3.1 s", "42 s", "2 min 5 s" are. */
export function durationText(ms: number | null | undefined): string | null {
  if (ms == null || ms < 1000) return null
  const s = Math.floor(ms / 1000)
  if (ms < 10_000) return `${s}.${Math.floor((ms % 1000) / 100)} s`
  if (s < 60) return `${s} s`
  if (s < 3600) return `${Math.floor(s / 60)} min${s % 60 ? ` ${s % 60} s` : ''}`
  return `${Math.floor(s / 3600)} h ${Math.floor((s % 3600) / 60)} min`
}

/** 0s .. 59s, 1m 05s, 1h 02m: a running step's timer. A clock behind the server's reads as 0s. */
export function elapsedText(ms: number): string {
  const s = Math.floor(Math.max(0, ms) / 1000)
  if (s < 60) return `${s}s`
  if (s < 3600) return `${Math.floor(s / 60)}m ${String(s % 60).padStart(2, '0')}s`
  return `${Math.floor(s / 3600)}h ${String(Math.floor(s / 60) % 60).padStart(2, '0')}m`
}

export const ERROR_WORDS = /error|exception|failed|fatal|traceback|denied|not found|no such|cannot|unable/i

/** The line of a failed call's output that says what went wrong: the first that reads like an error, else the last. */
export function errorLine(output: string | null | undefined): string | null {
  const lines = (output ?? '').split('\n').map((l) => l.trim()).filter((l) => l && !l.startsWith('... ('))
  const line = lines.find((l) => ERROR_WORDS.test(l)) ?? lines[lines.length - 1]
  return line ? line.slice(0, 200) : null
}
