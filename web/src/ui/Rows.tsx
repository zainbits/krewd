/** A chat's rows (the app's ChatScreen.kt rows and ToolCard.kt). */
import { useEffect, useMemo, useRef, useState } from 'react'
import {
  ArrowsClockwise, BellSimpleRinging, CalendarBlank, Check, Checks, ChatsCircle, File as FileIcon, Globe, Microphone, ArrowsLeftRight,
  ArrowBendDownRight, CaretRight, Folder, Hourglass, Kanban,
} from '@phosphor-icons/react'
import type { ChatItem, Noted, StorageStep } from '../lib/timeline'
import type { ChatRef, EngineInfo, FileRef } from '../lib/models'
import { store, useStore, type OutboxMsg } from '../lib/store'
import { bytes } from '../lib/format'
import { isTouch } from '../lib/device'
import { ChangesCard, EditCard } from './Diff'
import { WorkCard } from './Work'
import { ApprovalCard, AskCard, ProposalCard, SharedPlace } from './Cards'
import { CrewFace, lookFor } from './CrewFace'
import { MadeCards } from './MadeCards'
import { Markdown, TypedMarkdown, type TypedRefs } from './Markdown'
import { MessageFoot } from './MessageFoot'
import { jumpToPart, shownQuote } from './Notes'
import { navigate } from './nav'
import { reviewProposal } from './NewTask'
import { Thumb } from './Pictures'
import { HandedRest } from './Handed'
import { Button, Chip, Chips } from './kit'
import { sentText } from '../lib/message'
import { segments } from '../lib/refs'
import { isPicture } from '../lib/handed'

const baseName = (p: string) => p.split('/').pop() ?? p

export function SentFiles({ files }: { files: FileRef[] }) {
  const pics = files.filter((f) => isPicture(f))
  const rest = files.filter((f) => !pics.includes(f))
  const all = pics.map((f) => ({ path: `/api/attachments/${encodeURIComponent(baseName(f.path))}`, name: f.name }))
  return (
    <>
      {pics.length > 0 && <div className="thumbs">{all.map((p, i) => <Thumb key={p.path} path={p.path} name={p.name} all={all} at={i} />)}</div>}
      {rest.map((f) => (
        <Chip key={f.path} tone="onColor" icon={<FileIcon />} meta={bytes(f.size)} title="Download" onClick={() => store.download(`/api/attachments/${encodeURIComponent(baseName(f.path))}`, f.name)}>{f.name}</Chip>
      ))}
    </>
  )
}

function ChatChip({ chat: c, className }: { chat: ChatRef; className?: string }) {
  const sessions = useStore((s) => s.sessions)
  const engines = useStore((s) => s.engines)
  const s = sessions.find((x) => x.id === c.id)
  return (
    <Chip className={`chat-chip${className ? ` ${className}` : ''}`} disabled={!s} onClick={() => navigate(`/chat/${c.id}`)} title={s ? 'Open the chat' : 'That chat is gone'}
      icon={<CrewFace look={lookFor(s?.engine ?? c.engine, engines)} state="idle" size={16} animate={false} />} meta={c.relation || undefined}
      trailing={s ? <CaretRight className="chip-go" aria-hidden /> : undefined}>
      {s?.title ?? c.title ?? 'Chat'}
    </Chip>
  )
}

function ChatChips({ chats }: { chats: ChatRef[] }) {
  return <Chips>{chats.map((c) => <ChatChip key={c.id} chat={c} />)}</Chips>
}

/** The owner's text as Markdown, with its files and chats where they placed them: pictures, file and chat chips in the
 *  line. */
export function OwnText({ text, files, chats }: { text: string; files: FileRef[]; chats: ChatRef[] }) {
  const refs = useMemo((): TypedRefs => {
    const pics = files.filter((f) => f.path && isPicture(f))
    const all = pics.map((f) => ({ path: `/api/attachments/${encodeURIComponent(baseName(f.path))}`, name: f.name }))
    return {
      nameOf: (kind, n) => (kind === 'file' ? files[n]?.name : chats[n] && (chats[n].title ?? 'Chat')) ?? '',
      show: (kind, n) => {
        if (kind === 'chat') return chats[n] ? <ChatChip chat={chats[n]} className="inline-ref" /> : null
        const f = files[n]
        if (!f) return null
        const at = pics.indexOf(f)
        if (at >= 0) return <Thumb path={all[at].path} name={f.name} all={all} at={at} className="inline-ref" />
        return (
          <Chip className="inline-ref" tone="onColor" icon={<FileIcon />} meta={f.size != null ? bytes(f.size) : undefined} title="Download"
            onClick={f.path ? () => store.download(`/api/attachments/${encodeURIComponent(baseName(f.path))}`, f.name) : undefined}>{f.name}</Chip>
        )
      },
    }
  }, [files, chats])
  return <TypedMarkdown text={text} refs={refs} />
}

/** The line at the end of the owner's bubble: copy, when it was sent, and how its delivery goes. */
function Delivery({ item, busy }: { item: Extract<ChatItem, { type: 'user' }>; busy: boolean }) {
  const { state, how, delivery } = item
  let ticks: 'one' | 'two' | null = null
  let label = ''
  switch (state) {
    case 'sending': label = 'Sending…'; break
    case 'stored': ticks = 'one'; break
    case 'failed': label = isTouch() ? 'Not sent · tap to resend' : 'Not sent · click to resend'; break
    case 'cancelled': label = 'Not run (stopped)'; break
    case 'delivered': ticks = 'two'; label = how === 'steered' ? 'Steered' : ''; break
    case 'queued': case 'steering': ticks = 'one'; label = delivery === 'queue' || busy ? 'Queued' : ''; break
  }
  return (
    <MessageFoot text={sentText(item)} at={item.at}>
      {(label || ticks) && <>
        {label && <span>{label}</span>}
        {ticks === 'one' && <Check weight="bold" />}
        {ticks === 'two' && <Checks weight="bold" className="primary-ink" />}
      </>}
    </MessageFoot>
  )
}

export function UserBubble({ item, busy, local }: { item: Extract<ChatItem, { type: 'user' }>; busy: boolean; local?: OutboxMsg }) {
  const failed = item.state === 'failed'
  return (
    <div className="row-user">
      <div className={`bubble${failed ? ' failed' : ''}`} onClick={failed && local ? (e) => { if (!(e.target as Element).closest('a, button')) store.resend(local.clientId) } : undefined} title={failed ? local?.error : undefined}>
        {item.tabs.map((t) => <div key={t.id} className="bubble-tab"><Globe /> <span className="ellipsis">{t.title || t.url}</span></div>)}
        {item.notes.length > 0 && (
          <div className="sent-notes">
            {item.notes.map((n, i) => (
              <div key={i} className={`sent-note${n.ref ? ' jumps' : ''}`} title={n.ref ? 'Show where it is' : undefined}
                onClick={n.ref ? (e) => {
                  e.stopPropagation()
                  if (!(e.target as Element).closest('button, a')) jumpToPart(n.ref!) // a picture, file or link in the note opens itself
                } : undefined}>
                <span className="note-num sent">{i + 1}</span><div><div className="quote">{shownQuote(n.quote)}</div>{n.note && <OwnText text={n.note} files={item.attachments} chats={item.chats} />}</div>
              </div>
            ))}
          </div>
        )}
        {item.voice && <div className="voice-mark"><Microphone weight="fill" /> voice</div>}
        {item.text && <OwnText text={item.text} files={item.attachments} chats={item.chats} />}
        {(() => {
          // What the text and the notes do not place shows under it, as before.
          const placed = [item.text, ...item.notes.map((n) => n.note ?? '')].flatMap(segments)
          const chats = item.chats.filter((_, n) => !placed.some((p) => 'kind' in p && p.kind === 'chat' && p.n === n))
          const files = item.attachments.filter((_, n) => !placed.some((p) => 'kind' in p && p.kind === 'file' && p.n === n))
          return <>
            {chats.length > 0 && <ChatChips chats={chats} />}
            {files.length > 0 && <SentFiles files={files} />}
          </>
        })()}
        <Delivery item={item} busy={busy} />
        {failed && local && <div className="row-buttons"><Button variant="text" size="s" onClick={(e) => { e.stopPropagation(); store.discard(local.clientId) }}>Discard</Button></div>}
      </div>
    </div>
  )
}

function RoutineRun({ item }: { item: Extract<ChatItem, { type: 'user' }> }) {
  const [open, setOpen] = useState(false)
  const m = item.meta ?? {}
  const triggers: string[] = (m.triggers ?? []).filter((t: string) => t !== 'main')
  const label = [
    m.trigger === 'manual' ? 'Run now' : (m.attempt ?? 1) > 1 ? 'Retry' : 'Scheduled run',
    triggers.length ? triggers.join(', ') : null,
    (m.max_attempts ?? 1) > 1 ? `attempt ${m.attempt ?? 1} of ${m.max_attempts}` : null,
    m.version ? `v${m.version}` : null,
  ].filter(Boolean).join(' · ')
  return (
    <button className="routine-run" onClick={() => setOpen(!open)}>
      <div className="row-head"><CalendarBlank /> <span className="grow">{label}</span><span className="muted small">{item.state === 'queued' ? 'Queued' : item.state === 'cancelled' ? 'Not run' : open ? 'Hide' : 'Details'}</span></div>
      {m.continued && item.state !== 'cancelled' && <div className="small muted">Same agent session as the attempt above</div>}
      {open && <div className="run-text">{item.text}</div>}
    </button>
  )
}

/** The message Krewd starts a reminder's agent with: folded to "Reminder: <text>", the whole prompt on a click. */
function ReminderRun({ item }: { item: Extract<ChatItem, { type: 'user' }> }) {
  const [open, setOpen] = useState(false)
  const m = item.meta ?? {}
  return (
    <button className="routine-run" onClick={() => setOpen(!open)}>
      <div className="row-head"><BellSimpleRinging /> <span className="grow">Reminder{m.late ? ' (late)' : ''}: {m.text ?? ''}</span><span className="muted small">{item.state === 'queued' ? 'Queued' : item.state === 'cancelled' ? 'Not run' : open ? 'Hide' : 'Details'}</span></div>
      {open && <div className="run-text">{item.text}</div>}
    </button>
  )
}

/** What Krewd itself says to a card's agent or the board's manager: folded to one line, the whole prompt on a click. */
function BoardPrompt({ item }: { item: Extract<ChatItem, { type: 'user' }> }) {
  const [open, setOpen] = useState(false)
  return (
    <button className="routine-run" onClick={() => setOpen(!open)}>
      <div className="row-head">{item.purpose === 'wait' ? <Hourglass /> : <Kanban />} <span className="grow">{item.meta?.title ?? 'From the board'}</span><span className="muted small">{item.state === 'queued' ? 'Queued' : item.state === 'cancelled' ? 'Not run' : open ? 'Hide' : 'Details'}</span></div>
      {open && <div className="run-text">{item.text}</div>}
    </button>
  )
}

function FromChat({ item }: { item: Extract<ChatItem, { type: 'user' }> }) {
  const m = item.meta ?? {}
  const sessions = useStore((s) => s.sessions)
  const exists = sessions.some((s) => s.id === m.from)
  const head = item.purpose === 'result'
    ? (m.ok === false ? `No reply from ${m.from_title ?? 'a chat'}` : `Reply from ${m.kind === 'sub-agent' ? 'sub-agent' : 'chat'} ${m.from_title ?? ''}`)
    : `Message from ${m.from_title ?? 'another chat'}`
  return (
    <div className="from-chat">
      <button className="row-head link" disabled={!exists} onClick={() => navigate(`/chat/${m.from}`)}><ArrowBendDownRight /> {head}</button>
      <Markdown text={item.text} />
      <MessageFoot text={item.text} at={item.at} />
    </div>
  )
}

function Thought({ text }: { text: string }) {
  const [open, setOpen] = useState(false)
  return (
    <button className={`thought${open ? ' open' : ''}`} onClick={() => setOpen(!open)}>
      {open ? text : `Thinking: ${text.split('\n')[0]}`}
    </button>
  )
}

function ToolImages({ names }: { names: string[] }) {
  const all = names.map((n) => ({ path: `/api/tool-images/${encodeURIComponent(n)}`, name: n }))
  return <div className="thumbs">{all.map((p, i) => <Thumb key={p.path} path={p.path} name={p.name} all={all} at={i} />)}</div>
}

/** The turn's files that no reply shows itself (lib/handed). Each takes a margin note, as part `f<i>` of the row. */
/** The chat moved to another agent. Before 0.66 the agent that left wrote a handover (`summary`): behind a click. */
function SwitchRow({ item }: { item: Extract<ChatItem, { type: 'switch' }> }) {
  const [open, setOpen] = useState(false)
  return (
    <div className="switch-row">
      <button className="row-head" disabled={!item.summary} onClick={() => setOpen(!open)}>
        <ArrowsLeftRight /> <span className="grow">Now on {item.toName}</span>
        <span className="muted small">{item.summary ? (open ? 'Hide handover' : 'Handover') : `from ${item.fromName}`}</span>
      </button>
      {open && item.summary && <Markdown text={item.summary} />}
    </div>
  )
}

const toolImages = (t: { images: string[] }) => (t.images.length > 0 ? <ToolImages names={t.images} /> : null)

/** `live`: a reply being written, or the chat's last work row while the turn runs. `last`: the chat's last row. `awaiting`: an edit waiting for the owner's OK. */
export function ChatRow({ item, busy, engines, live, last, local, awaiting }: { item: ChatItem; busy: boolean; engines: EngineInfo[]; live: boolean; last?: boolean; local?: OutboxMsg; awaiting?: boolean }) {
  const proposals = useStore((s) => s.proposals)
  const asks = useStore((s) => s.asks)
  const sessions = useStore((s) => s.sessions)
  switch (item.type) {
    case 'user':
      if (item.purpose === 'routine') return <RoutineRun item={item} />
      if (item.purpose === 'reminder') return <ReminderRun item={item} />
      if (item.purpose === 'board' || item.purpose === 'manager') return <BoardPrompt item={item} />
      if (item.purpose === 'wait') return <BoardPrompt item={item} />
      if (item.purpose === 'compact') return <div className="center-note"><ArrowsClockwise /> {item.state === 'queued' ? 'Compact queued: after this turn' : item.state === 'cancelled' ? 'Compact not run (stopped)' : 'Compacting the context'}</div>
      if (item.purpose === 'switch') {
        const to = engines.find((e) => e.id === item.meta?.to)?.name ?? item.meta?.to ?? 'another agent'
        return <div className="center-note"><ArrowsLeftRight /> {item.state === 'queued' ? `Moving to ${to} after this turn` : item.state === 'cancelled' ? `Move to ${to} cancelled (stopped)` : `Moving to ${to}`}</div>
      }
      if (item.purpose === 'result' || item.purpose === 'prompt') return <FromChat item={item} />
      return <UserBubble item={item} busy={busy} local={local} />
    case 'text':
      return item.role === 'thought' ? <Thought text={item.text} /> : <StreamedReply itemKey={item.key} text={item.text} at={item.at} shows={item.shows} names={item.names} noted={item.noted} live={live} last={!!last} />
    case 'storage':
      return <StorageRow steps={item.steps} />
    case 'work':
      return <WorkCard item={item} busy={busy} live={live} images={toolImages} />
    case 'tool':
      // Outside a run only as an edit that shows its changes.
      return item.diffs.length > 0
        ? <EditCard item={item} busy={busy} awaiting={!!awaiting} />
        : <WorkCard item={{ type: 'work', key: `work-${item.key}`, steps: [item] }} busy={busy} live={false} images={toolImages} />
    case 'changes':
      return <ChangesCard item={item} />
    case 'plan':
      return (
        <div className="plan-card">
          <div className="title-s">Plan</div>
          {item.entries.map((e, i) => <div key={i} className={`plan-entry ${e.status}`}><span className="mark">{e.status === 'completed' ? '✓' : e.status === 'in_progress' ? '→' : '○'}</span>{e.content}</div>)}
        </div>
      )
    case 'approval':
      return <div id={item.key}><ApprovalCard approval={item.approval} engines={engines} compact /></div>
    case 'chats':
      return <ChatChips chats={item.chats} />
    case 'files':
      return <HandedRest itemKey={item.key} files={item.files} />
    case 'cards':
      return <MadeCards cards={item.cards} />
    case 'link': {
      const exists = sessions.some((s) => s.id === item.chatId)
      const what = item.kind === 'prompt' ? 'Sent a message to' : item.kind === 'subagent' || item.returns ? 'Started a sub-agent:' : 'Started a side session:'
      return <button className="link-row" disabled={!exists} onClick={() => navigate(`/chat/${item.chatId}`)}><ChatsCircle /> {what} <b className="ellipsis">{item.title}</b></button>
    }
    case 'proposal': {
      const p = proposals.find((x) => x.id === item.proposal.id) ?? item.proposal
      if (p.status !== 'pending') {
        return (
          <button className="link-row" disabled={!p.result_id} onClick={() => p.result_id && navigate(`/chat/${p.result_id}`)}>
            <ChatsCircle /> Proposal {p.status === 'sent' ? 'sent' : p.status === 'dismissed' ? 'dismissed' : p.status}: <b className="ellipsis">{p.title || p.text.split('\n')[0]}</b>
          </button>
        )
      }
      return <ProposalCard proposal={p} engines={engines} sessions={sessions} onReview={() => reviewProposal(p)} />
    }
    case 'ask': {
      // Pending: answered right here. Done: the question and the answer stay in the chat.
      const pending = asks.find((x) => x.id === item.ask.id)
      if (pending) return <div id={item.key}><AskCard ask={pending} engines={engines} inChat /></div>
      const a = item.ask
      return (
        <div className="ask-done">
          <span className="muted small">{a.kind === 'location' ? 'Asked for your location' : 'Asked you'}</span>
          <span className="ask-answer">{a.question}</span>
          {a.status === 'answered' && a.kind === 'location' && a.location
            ? <><span className="muted small">{a.location.auto ? 'Shared without asking (your phone setting)' : 'You shared'}</span><SharedPlace location={a.location} /></>
            : a.status === 'answered'
            ? <><span className="muted small">You answered</span><b className="ask-answer">{a.answer}</b></>
            : <span className="muted small">{a.status === 'cancelled' ? 'Declined' : a.status === 'expired' ? 'No answer in time' : 'Not answered'}</span>}
        </div>
      )
    }
    case 'switch':
      return <SwitchRow item={item} />
    case 'notice':
      return <div className={`notice-line${item.error ? ' error-ink' : ' muted'}`}>{item.text}</div>
  }
}

/**
 * A reply being written comes out at an even pace, whole words at a time (the app's StreamText.kt): faster when
 * far behind, so it never lags much; a finished reply shows at once.
 */
function useSmoothText(text: string, live: boolean): string {
  // What is already there shows at once (a chat opened mid-reply); only new words are paced.
  const [shown, setShown] = useState(text.length)
  const target = useRef(text)
  target.current = text
  const wasLive = useRef(live)
  useEffect(() => {
    if (!live) {
      setShown(text.length)
      return
    }
    wasLive.current = true
    let raf = 0
    let last = performance.now()
    const tick = (now: number) => {
      const dt = Math.min(100, now - last)
      last = now
      setShown((n) => {
        const goal = target.current.length
        if (n >= goal) return n
        const behind = goal - n
        const rate = Math.max(45, behind * 2.2) // characters a second
        let next = Math.min(goal, n + Math.max(1, Math.round((rate * dt) / 1000)))
        const space = target.current.indexOf(' ', next)
        if (space > 0 && space - next < 12) next = space + 1
        return Math.min(goal, next)
      })
      raf = requestAnimationFrame(tick)
    }
    raf = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(raf)
  }, [live]) // eslint-disable-line react-hooks/exhaustive-deps
  return live ? text.slice(0, shown) : text
}

/** Note [n] of the message a reply answers, behind its number there: what it was on (a click shows it) and what it said. */
function NoteCard({ noted, n }: { noted: Noted; n: number }) {
  const note = noted.notes[n - 1]
  return (
    <div className="note-card">
      <button type="button" className="note-quote" disabled={!note.ref} title={note.ref ? 'Show where it is' : undefined} onClick={() => jumpToPart(note.ref!)}>{shownQuote(note.quote)}</button>
      {note.note && <OwnText text={note.note} files={noted.files} chats={noted.chats} />}
    </div>
  )
}

function StreamedReply({ itemKey, text, at, shows, names, noted, live, last }: { itemKey: string; text: string; at?: string; shows?: FileRef[]; names?: FileRef[]; noted?: Noted; live: boolean; last: boolean }) {
  const shown = useSmoothText(text, live)
  const streaming = live || shown.length < text.length
  const answers = useMemo(() => noted && { count: noted.notes.length, show: (n: number) => <NoteCard noted={noted} n={n} /> }, [noted])
  // A finished reply takes margin notes (Notes.tsx): its parts carry ids, the reply its timeline key.
  return (
    <div className="reply-row">
      <div className="reply" data-item={streaming ? undefined : itemKey}><Markdown text={shown} live={streaming} notes={!streaming} shows={streaming ? undefined : shows} names={streaming ? undefined : names} answers={answers} /></div>
      {/* Written once the agent went on to its next step, also while the turn runs. */}
      <MessageFoot text={text} at={at} quiet={(live && last) || shown.length < text.length} />
    </div>
  )
}

function StorageRow({ steps }: { steps: StorageStep[] }) {
  const done = steps.filter((s) => s.state === 'done')
  const failed = steps.filter((s) => s.state === 'failed').length
  const active = steps.find((s) => s.state === 'running')
  const noun = done.every((s) => s.op === 'put') ? 'file' : 'change'
  const summary = [
    done.length && `${done.length} ${noun}${done.length === 1 ? '' : 's'}${noun === 'file' ? ' saved' : ''}`,
    active && `${active.label}…`,
    failed && `${failed} need${failed === 1 ? 's' : ''} attention`,
  ].filter(Boolean).join(' · ')
  return (
    <details className="storage-history">
      <summary className={failed ? 'error-ink' : 'muted'}>
        <Folder className={failed ? 'error-ink' : 'primary-ink'} />Phone · {summary}<CaretRight />
      </summary>
      <div>{steps.map((step) => (
        <div key={step.id}>{step.path}
          <div className={step.state === 'failed' ? 'small error-ink' : 'small muted'}>{step.label}</div>
        </div>
      ))}</div>
    </details>
  )
}
