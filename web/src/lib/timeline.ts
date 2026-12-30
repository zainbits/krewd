/**
 * Folds a chat's durable events into rows (the app's Timeline.kt). Text events append to the row with the same
 * message id; tool, plan, approval and proposal events replace their row, so replaying the log and applying live
 * events give the same rows.
 */
import type { Approval, Ask, ChatRef, FileRef, KrewdEvent, Proposal, BrowserTabRef } from './models'
import type { CardRef } from './board'
import type { FileDiff } from './diff'
import { NotedTurn } from './noteTags.ts'
import { assignFiles } from './handed.ts'

export interface Note { quote: string; note?: string; ref?: string | null }
/** A message's margin notes, with the files and chats placed in them. */
export interface Noted { notes: Note[]; files: FileRef[]; chats: ChatRef[] }

export interface StorageStep {
  id: string
  path: string
  op: 'put' | 'move' | 'mkdir'
  state: 'running' | 'done' | 'failed'
  label: string
}

export type ChatItem =
  | { type: 'storage'; key: string; steps: StorageStep[] }
  | {
      type: 'user'; key: string; seq: number; text: string; attachments: FileRef[]; tabs: BrowserTabRef[]; messageId?: string
      clientId?: string; delivery?: string; state?: string
      /** It waits above the composer for the running turn (queued while one ran), not in the chat. */
      waits?: boolean
      /** In a card's chat: it waits for the card's turn on the board, not for this chat's turn. */
      parked?: boolean
      /** The owner edits it (state `editing`) and the turn it waited for has ended: it is held for them. */
      passed?: boolean
      /** Changed by the owner while it waited. */
      edited?: boolean; how?: string; purpose?: string; meta: any; chats: ChatRef[]
      notes: Note[]; voice: boolean
      /** When the owner sent it (ISO), also when it waited for its turn. */
      at?: string
    }
  | { type: 'link'; key: string; kind: string; chatId: string; title: string; returns: boolean }
  | { type: 'proposal'; key: string; proposal: Proposal }
  | { type: 'ask'; key: string; ask: Ask }
  | { type: 'switch'; key: string; fromName: string; toName: string; summary?: string | null }
  | TextItem
  | ToolItem
  | WorkItem
  | ChangesItem
  | { type: 'plan'; key: string; entries: { content: string; status: string }[] }
  | { type: 'approval'; key: string; approval: Approval }
  | { type: 'chats'; key: string; chats: ChatRef[] }
  | { type: 'files'; key: string; files: FileRef[] }
  /** The cards the turn put on the task board, as they were called then. */
  | { type: 'cards'; key: string; cards: CardRef[] }
  | { type: 'notice'; key: string; text: string; error: boolean }

export interface TextItem {
  type: 'text'; key: string; role: string; text: string
  /** The turn's files this reply shows where it names them, and all it names (lib/handed); known when its turn ends. */
  shows?: FileRef[]
  names?: FileRef[]
  /** When its last words came (ISO). */
  at?: string
  /** The margin notes it answers, by their numbers (lib/noteTags). */
  noted?: Noted
}
export interface ToolItem {
  type: 'tool'; key: string; title: string; kind?: string; status?: string; input?: string | null; output?: string | null; images: string[]
  /** The files an edit changes, as the server's unified hunks (docs/api.md, Tool calls). */
  diffs: FileDiff[]
  /** How long it took once done, a command's exit code, and when the server first heard of it (epoch ms). */
  ms?: number; exit?: number; started?: number
}
/** A run of the agent's work between two replies, shown as one row: tool calls and the thoughts among them, in
 *  order. Made by groupWork, never by the server. */
export interface WorkItem { type: 'work'; key: string; steps: (ToolItem | TextItem)[] }
/** One file's changes in a turn: every edit of it, in order. */
export interface FileChange { path: string; adds: number; dels: number; op?: string; diffs: FileDiff[] }
/** The files a turn changed, shown when it ends (only when it made more than one edit). */
export interface ChangesItem { type: 'changes'; key: string; files: FileChange[] }

export const isDone = (t: ToolItem) => t.status === 'completed' || t.status === 'failed'
export const isThought = (it: ChatItem): it is TextItem => it.type === 'text' && it.role === 'thought'

/**
 * Folds each run of tool calls, and the thoughts among them, into one work row. A run ends at anything else (a
 * reply, a message, a plan, an approval) and at an edit that shows its diff, which stands by itself. Thoughts with
 * no tool call near them stay as they are. The run's key is its first row's, so it stays the same row as it grows.
 */
export function groupWork(items: ChatItem[]): ChatItem[] {
  if (!items.some((it) => it.type === 'tool')) return items
  const out: ChatItem[] = []
  let run: (ToolItem | TextItem)[] = []
  const flush = () => {
    if (run.some((it) => it.type === 'tool')) out.push({ type: 'work', key: `work-${run[0].key}`, steps: run })
    else out.push(...run)
    run = []
  }
  for (const it of items) {
    if ((it.type === 'tool' && !it.diffs.length) || isThought(it)) run.push(it as ToolItem | TextItem)
    else { flush(); out.push(it) }
  }
  flush()
  return out
}

export class Timeline {
  items: ChatItem[] = []
  private index = new Map<string, number>()
  private storageKey?: string
  private storageRows = new Map<string, string>()
  private messages = new Map<string, string>()
  /** The running turn's edits that carry a diff (row keys, in order), for its "Changed files" row. */
  private turnEdits = new Set<string>()
  /** The running turn's replies (row keys, in order), for the files they name. */
  private turnReplies = new Set<string>()
  /** The message whose margin notes the running turn answers. */
  private noted = new NotedTurn<Noted>()
  clientIds = new Set<string>()
  lastSeq = 0

  apply(e: KrewdEvent): boolean {
    if (e.seq <= this.lastSeq) return false
    this.lastSeq = e.seq
    const p = e.payload ?? {}
    switch (e.kind) {
      case 'user': {
        const meta = p.meta ?? {}
        const item: ChatItem = {
          type: 'user', key: `user-${e.seq}`, seq: e.seq, text: p.text ?? '', attachments: p.attachments ?? [], tabs: p.tabs ?? [],
          messageId: p.message_id ?? undefined, clientId: p.client_id ?? undefined, delivery: p.delivery ?? undefined,
          // Older servers do not say: anything not steered waited.
          waits: !!p.message_id && (p.waits ?? p.delivery !== 'steer'),
          state: p.message_id ? 'queued' : 'delivered', purpose: p.purpose ?? undefined, meta, chats: p.chats ?? [],
          notes: p.notes ?? [], voice: !!meta.voice, edited: !!p.edited, at: e.created_at,
        }
        this.add(item)
        if (!item.messageId) this.joined(item)
        if (item.messageId) this.messages.set(item.messageId, item.key)
        if (item.clientId) this.clientIds.add(item.clientId)
        return true
      }
      case 'message': {
        const key = this.messages.get(p.id)
        const at = key ? this.index.get(key) : undefined
        if (at === undefined) return false
        const item = this.items[at]
        if (item.type !== 'user') return false
        const waits = (s?: string) => s === 'queued' || s === 'steering' || s === 'editing' || s === 'withdrawn'
        const c = p.content // an edit: the message as it is now
        const changed = c ? { text: c.text ?? '', attachments: c.attachments ?? [], tabs: c.tabs ?? [], chats: c.chats ?? [], notes: c.notes ?? [], edited: true } : {}
        const updated = { ...item, ...changed, passed: p.state === 'editing' ? item.passed : undefined, state: p.state, parked: !!p.parked, how: p.delivered_how ?? undefined, delivery: p.delivery ?? item.delivery,
          // Queued again (a steer that came too late): it now waits for the next turn.
          waits: p.state === 'queued' ? true : item.waits }
        // Taken back (`withdrawn`), it is out of the chat (snapshot) but keeps its place, for Undo.
        if (waits(item.state) && !waits(p.state)) {
          // A message that waited joins the chat where it was sent to the agent (or stopped), not where it was written.
          this.remove(at)
          this.add(updated)
          if (updated.state === 'delivered') this.joined(updated)
        } else this.items[at] = updated
        return true
      }
      case 'text': {
        const key = `text-${p.message_id ?? e.seq}`
        const at = this.index.get(key)
        const old = at !== undefined ? this.items[at] : undefined
        if (old?.type === 'text') this.items[at!] = { ...old, text: old.text + (p.text ?? ''), at: e.created_at }
        else this.add({ type: 'text', key, role: p.role ?? 'assistant', text: p.text ?? '', at: e.created_at, noted: this.noted.now })
        if ((p.role ?? 'assistant') === 'assistant') { this.turnReplies.add(key); this.noted.replied() }
        return true
      }
      case 'tool': {
        const key = `tool-${p.tool_call_id ?? e.seq}`
        this.put({ type: 'tool', key, title: p.title ?? 'Tool', kind: p.kind ?? undefined, status: p.status ?? undefined,
          input: p.input ?? null, output: p.output ?? null, images: p.images ?? [], diffs: p.diffs ?? [], ms: p.ms ?? undefined, exit: p.exit ?? undefined, started: p.started ?? undefined })
        if (p.diffs?.length) this.turnEdits.add(key)
        return true
      }
      case 'plan': {
        const key = [...this.index.keys()].find((k) => k.startsWith('plan-open')) ?? `plan-open-${e.seq}`
        this.put({ type: 'plan', key, entries: (p.entries ?? []).map((x: any) => ({ content: x.content ?? '', status: x.status ?? 'pending' })) })
        return true
      }
      case 'approval':
        this.put({ type: 'approval', key: `approval-${p.id}`, approval: p as Approval })
        return true
      case 'error':
        this.add({ type: 'notice', key: `error-${e.seq}`, text: p.message ?? 'Something went wrong', error: true })
        return true
      case 'link':
        if (!p.chat_id) return false
        this.add({ type: 'link', key: `link-${e.seq}`, kind: p.kind ?? 'side', chatId: p.chat_id, title: p.title || 'Chat', returns: !!p.returns })
        return true
      case 'proposal':
        if (!p.id) return false
        this.put({ type: 'proposal', key: `proposal-${p.id}`, proposal: p as Proposal })
        return true
      case 'ask':
        if (!p.id) return false
        this.put({ type: 'ask', key: `ask-${p.id}`, ask: p as Ask })
        return true
      case 'switch':
        this.add({ type: 'switch', key: `switch-${e.seq}`, fromName: p.from_name ?? p.from ?? '', toName: p.to_name ?? p.to ?? '', summary: p.summary })
        return true
      case 'compact':
        this.add({
          type: 'notice', key: `compact-${e.seq}`, error: !p.ok,
          text: !p.ok ? 'Compacting did not finish; the context is unchanged'
            : p.how === 'native' ? 'Context compacted by the agent'
            : 'Context compacted: a fresh agent session continues from the handover above',
        })
        return true
      case 'storage_activity': {
        const step: StorageStep = p
        const key = this.storageRows.get(step.id) ?? (this.storageKey ??= `storage-${step.id}`)
        this.storageRows.set(step.id, key)
        const row = this.items[this.index.get(key) ?? -1]
        const steps = row?.type === 'storage' ? row.steps.slice() : []
        const at = steps.findIndex((s) => s.id === step.id)
        if (at < 0) steps.push(step)
        else steps[at] = step
        this.put({ type: 'storage', key, steps })
        return true
      }
      case 'turn_end': {
        if (this.storageKey) {
          const row = this.items[this.index.get(this.storageKey) ?? -1]
          if (row?.type === 'storage') {
            this.put({ ...row, steps: row.steps.map((s) => s.state === 'running'
              ? { ...s, state: 'failed', label: 'Unconfirmed' } : s) })
          }
          this.storageKey = undefined
        }
        this.closePlan()
        this.noted.ended()
        this.items.forEach((it, i) => { if (it.type === 'user' && it.state === 'editing') this.items[i] = { ...it, passed: true } })
        const changes = this.changes(e.seq)
        if (changes) this.add(changes)
        if (p.chats?.length) this.add({ type: 'chats', key: `chats-${e.seq}`, chats: p.chats })
        const files = this.placeFiles(p.files ?? [])
        if (files.length) this.add({ type: 'files', key: `files-${e.seq}`, files })
        if (p.cards?.length) this.add({ type: 'cards', key: `cards-${e.seq}`, cards: p.cards })
        const reason = p.stop_reason
        if (reason === 'cancelled') this.add({ type: 'notice', key: `end-${e.seq}`, text: 'Stopped', error: false })
        else if (reason === 'max_tokens' || reason === 'max_turn_requests') this.add({ type: 'notice', key: `end-${e.seq}`, text: "Stopped at the agent's limit", error: true })
        else if (reason === 'refusal') this.add({ type: 'notice', key: `end-${e.seq}`, text: 'The agent declined this request', error: true })
        return true
      }
      default:
        return false
    }
  }

  private joined(m: { notes: Note[]; attachments: FileRef[]; chats: ChatRef[] }) {
    this.noted.joined({ notes: m.notes, files: m.attachments, chats: m.chats }, m.notes.length)
  }

  snapshot(): ChatItem[] {
    return this.items.filter((it) => it.type !== 'user' || it.state !== 'withdrawn')
  }

  /** Gives the turn's replies the files they name; what stays is for the row under them. */
  private placeFiles(files: FileRef[]): FileRef[] {
    const replies = [...this.turnReplies].map((k) => this.items[this.index.get(k) ?? -1]).filter((t): t is TextItem => t?.type === 'text')
    this.turnReplies.clear()
    const { placed, named, rest } = assignFiles(replies, files)
    for (const [key, names] of named) {
      const at = this.index.get(key)!
      this.items[at] = { ...(this.items[at] as TextItem), names, shows: placed.get(key) }
    }
    return rest
  }

  /** The files the turn that just ended changed: only when it made more than one edit (one shows its own diff). */
  private changes(seq: number): ChangesItem | null {
    const edits = [...this.turnEdits].map((k) => this.items[this.index.get(k) ?? -1]).filter((t): t is ToolItem => t?.type === 'tool' && t.status !== 'failed' && t.diffs.length > 0)
    this.turnEdits.clear()
    if (edits.length < 2) return null
    const byPath = new Map<string, FileDiff[]>()
    for (const edit of edits) for (const d of edit.diffs) byPath.set(d.path, [...(byPath.get(d.path) ?? []), d])
    const files = [...byPath].map(([path, diffs]): FileChange => ({
      path, diffs, adds: diffs.reduce((n, d) => n + d.adds, 0), dels: diffs.reduce((n, d) => n + d.dels, 0),
      op: diffs[diffs.length - 1].op === 'delete' ? 'delete' : diffs[0].op === 'add' ? 'add' : undefined,
    }))
    return { type: 'changes', key: `changes-${seq}`, files }
  }

  private closePlan() {
    const key = [...this.index.keys()].find((k) => k.startsWith('plan-open'))
    if (!key) return
    const at = this.index.get(key)!
    this.index.delete(key)
    const closed = key.replace('plan-open', 'plan')
    this.items[at] = { ...this.items[at], key: closed } as ChatItem
    this.index.set(closed, at)
  }

  private remove(at: number) {
    this.items.splice(at, 1)
    this.index.clear()
    this.items.forEach((it, i) => this.index.set(it.key, i))
  }

  private add(item: ChatItem) {
    this.index.set(item.key, this.items.length)
    this.items.push(item)
  }

  private put(item: ChatItem) {
    const at = this.index.get(item.key)
    if (at === undefined) this.add(item)
    else this.items[at] = item
  }
}
