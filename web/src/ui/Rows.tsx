/** A chat's rows (the app's ChatScreen.kt rows and ToolCard.kt). */
import { useEffect, useRef, useState } from 'react'
import {
  ArrowsClockwise, BellSimpleRinging, CalendarBlank, Check, Checks, ChatsCircle, DownloadSimple, File as FileIcon, Globe, Microphone, Quotes, ArrowsLeftRight, Eye,
  CheckCircle, XCircle, ArrowBendDownRight, CaretRight,
} from '@phosphor-icons/react'
import type { ChatItem } from '../lib/timeline'
import type { ChatRef, EngineInfo, FileRef } from '../lib/models'
import { store, useStore, type OutboxMsg } from '../lib/store'
import { bytes } from '../lib/format'
import { toolView } from '../lib/toolView'
import { DiffBlock } from './Diff'
import { ApprovalCard, AskCard, ProposalCard, SharedPlace } from './Cards'
import { CrewFace, lookFor } from './CrewFace'
import { Markdown } from './Markdown'
import { jumpToPart, shownQuote } from './Notes'
import { openLightbox } from './Lightbox'
import { navigate } from './nav'
import { reviewProposal } from './NewTask'
import { openPreview } from './Preview'
import { Button, Chip, Chips } from './kit'
import { hasRefs, segments } from '../lib/refs'

const IMAGE = /\.(png|jpe?g|gif|webp|avif|bmp)$/i
const baseName = (p: string) => p.split('/').pop() ?? p

function useBlob(path: string | null) {
  const [url, setUrl] = useState<string | null>(null)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    if (!path) return
    let live = true
    let made: string | null = null
    store.blobUrl(path).then((u) => { made = u; if (live) setUrl(u); else URL.revokeObjectURL(u) }, () => live && setFailed(true))
    return () => { live = false; if (made) URL.revokeObjectURL(made) }
  }, [path])
  return { url, failed }
}

function Thumb({ path, name, all, at, className }: { path: string; name: string; all: { path: string; name: string }[]; at: number; className?: string }) {
  const { url, failed } = useBlob(path)
  const open = async () => {
    const list = await Promise.all(all.map(async (x) => ({ src: await store.blobUrl(x.path), name: x.name })))
    openLightbox(list, at)
  }
  if (failed) return <Chip icon={<FileIcon />}>{name}</Chip>
  // The picture whole, at its own aspect ratio, scaled down to fit the box the class sets (never cropped).
  return <button className={`thumb${url ? '' : ' loading'}${className ? ` ${className}` : ''}`} onClick={open} title={name}>{url ? <img src={url} alt={name} /> : <span className="spinner" />}</button>
}

export function SentFiles({ files }: { files: FileRef[] }) {
  const pics = files.filter((f) => IMAGE.test(f.name) || f.mime?.startsWith('image/'))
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

/** A sent message's text with its files and chats where the owner placed them (lib/refs): pictures and chips in
 *  the line. */
function PlacedText({ text, files, chats }: { text: string; files: FileRef[]; chats: ChatRef[] }) {
  const pics = files.filter((f) => f.path && (IMAGE.test(f.name) || f.mime?.startsWith('image/')))
  const all = pics.map((f) => ({ path: `/api/attachments/${encodeURIComponent(baseName(f.path))}`, name: f.name }))
  return (
    <div className="bubble-text">
      {segments(text).map((seg, i) => {
        if ('text' in seg) return <span key={i}>{seg.text}</span>
        if (seg.kind === 'chat') return chats[seg.n] ? <ChatChip key={i} chat={chats[seg.n]} className="inline-ref" /> : null
        const f = files[seg.n]
        if (!f) return null
        const at = pics.indexOf(f)
        if (at >= 0) return <Thumb key={i} path={all[at].path} name={f.name} all={all} at={at} className="inline-ref" />
        return (
          <Chip key={i} className="inline-ref" tone="onColor" icon={<FileIcon />} meta={f.size != null ? bytes(f.size) : undefined} title="Download"
            onClick={f.path ? () => store.download(`/api/attachments/${encodeURIComponent(baseName(f.path))}`, f.name) : undefined}>{f.name}</Chip>
        )
      })}
    </div>
  )
}

function Delivery({ state, how, delivery, busy }: { state?: string; how?: string; delivery?: string; busy: boolean }) {
  let ticks: 'one' | 'two' | null = null
  let label = ''
  switch (state) {
    case 'sending': label = 'Sending…'; break
    case 'stored': ticks = 'one'; break
    case 'failed': label = 'Not sent · click to resend'; break
    case 'cancelled': label = 'Not run (stopped)'; break
    case 'delivered': ticks = 'two'; label = how === 'steered' ? 'Steered' : ''; break
    case 'queued': case 'steering': ticks = 'one'; label = delivery === 'queue' || busy ? 'Queued' : ''; break
  }
  if (!ticks && !label) return null
  return (
    <div className="delivery-line">
      {label && <span>{label}</span>}
      {ticks === 'one' && <Check weight="bold" />}
      {ticks === 'two' && <Checks weight="bold" className="primary-ink" />}
    </div>
  )
}

export function UserBubble({ item, busy, local }: { item: Extract<ChatItem, { type: 'user' }>; busy: boolean; local?: OutboxMsg }) {
  const failed = item.state === 'failed'
  return (
    <div className="row-user">
      <div className={`bubble${failed ? ' failed' : ''}`} onClick={failed && local ? () => store.resend(local.clientId) : undefined} title={failed ? local?.error : undefined}>
        {item.tabs.map((t) => <div key={t.id} className="bubble-tab"><Globe /> <span className="ellipsis">{t.title || t.url}</span></div>)}
        {item.notes.length > 0 && (
          <div className="sent-notes">
            {item.notes.map((n, i) => (
              <div key={i} className={`sent-note${n.ref ? ' jumps' : ''}`} title={n.ref ? 'Show where it is' : undefined}
                onClick={n.ref ? (e) => { e.stopPropagation(); jumpToPart(n.ref!) } : undefined}>
                <Quotes /><div><div className="quote">{shownQuote(n.quote)}</div>{n.note && <div>{n.note}</div>}</div>
              </div>
            ))}
          </div>
        )}
        {item.voice && <div className="voice-mark"><Microphone weight="fill" /> voice</div>}
        {item.text && (hasRefs(item.text)
          ? <PlacedText text={item.text} files={item.attachments} chats={item.chats} />
          : <div className="bubble-text">{item.text}</div>)}
        {(() => {
          // What the text does not place shows under it, as before.
          const placed = segments(item.text)
          const chats = item.chats.filter((_, n) => !placed.some((p) => 'kind' in p && p.kind === 'chat' && p.n === n))
          const files = item.attachments.filter((_, n) => !placed.some((p) => 'kind' in p && p.kind === 'file' && p.n === n))
          return <>
            {chats.length > 0 && <ChatChips chats={chats} />}
            {files.length > 0 && <SentFiles files={files} />}
          </>
        })()}
        <Delivery state={item.state} how={item.how} delivery={item.delivery} busy={busy} />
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

/** How long a running step has taken, from `started` (the server's clock, epoch ms), counted once a second. */
export function LiveTimer({ started }: { started?: number }) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (started === undefined) return
    const id = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(id)
  }, [started])
  if (started === undefined) return null
  const s = Math.max(0, Math.floor((now - started) / 1000))
  const text = s < 60 ? `${s}s` : s < 3600 ? `${Math.floor(s / 60)}m ${String(s % 60).padStart(2, '0')}s` : `${Math.floor(s / 3600)}h ${String(Math.floor(s / 60) % 60).padStart(2, '0')}m`
  return <span className="live-timer">{text}</span>
}

export function ToolCard({ item }: { item: Extract<ChatItem, { type: 'tool' }> }) {
  const [open, setOpen] = useState(false)
  const view = toolView(item)
  const failed = item.status === 'failed'
  const running = !failed && item.status !== 'completed'
  // An edit that carries its changes shows them, as on the phone (Diff.tsx).
  if (item.diffs.length > 0) {
    return (
      <div className="col" style={{ gap: 6 }}>
        {item.diffs.map((d) => <DiffBlock key={d.path} diff={d} head state={failed ? 'failed' : item.status === 'completed' ? 'done' : 'running'} />)}
        {failed && view.output && <Terminal command={null} output={view.output} failed />}
      </div>
    )
  }
  return (
    <div className={`tool-card${failed ? ' failed' : ''}${open ? ' open' : ''}`}>
      <button className="tool-head" onClick={() => setOpen(!open)} aria-expanded={open}>
        <span className={`glyph${running ? ' breathing' : ''}`}>{view.glyph}</span>
        {open ? (
          <span className="grow col"><span className="title-s">{view.label}</span>{view.description && <span className="small muted">{view.description}</span>}</span>
        ) : <span className={`grow mono ellipsis${running ? ' shimmer' : ''}`}>{view.command ?? item.title}</span>}
        {item.status === 'completed' ? <CheckCircle className="muted" /> : failed ? <XCircle className="error-ink" /> : <LiveTimer started={item.started} />}
      </button>
      {open && (
        <div className="tool-body">
          {view.command !== null ? <Terminal command={view.command} output={view.output} failed={failed} /> : (
            <>
              {view.fields.length > 0 && (
                <dl className="fields">{view.fields.map(([k, v]) => <div key={k}><dt>{k}</dt><dd>{v}</dd></div>)}</dl>
              )}
              {view.output && <Terminal command={null} output={view.output} failed={failed} />}
            </>
          )}
          {item.images.length > 0 && <ToolImages names={item.images} />}
        </div>
      )}
      {!open && item.images.length > 0 && <ToolImages names={item.images} />}
    </div>
  )
}

function Terminal({ command, output, failed }: { command: string | null; output: string | null; failed: boolean }) {
  return (
    <div className="terminal">
      {command && <div className="term-cmd"><span className="term-prompt">$</span> {command}</div>}
      {command && output && <hr />}
      {output && <pre className={failed ? 'term-error' : ''}>{output}</pre>}
      {command && !output && <div className="term-muted">{failed ? 'failed' : 'no output yet'}</div>}
    </div>
  )
}

/** Handed-back files Krewd shows as pictures (the app's showsInline): images small enough to fetch by themselves. */
const HANDED_IMAGE_MAX = 40 * 1024 * 1024
const showsInline = (f: FileRef) => (IMAGE.test(f.name) || !!f.mime?.startsWith('image/')) && (f.size ?? 0) <= HANDED_IMAGE_MAX

/** Pictures the agent handed back, shown as they are (the app's HandedImages): whole, at their own aspect ratio,
 *  as large as the column allows up to a height limit; a click opens them full size. */
function HandedImages({ files }: { files: FileRef[] }) {
  const all = files.map((f) => ({ path: `/api/files?path=${encodeURIComponent(f.path)}`, name: f.name }))
  return (
    <div className={`thumbs handed-pics${all.length > 1 ? ' several' : ''}`}>
      {all.map((p, i) => <Thumb key={p.path} path={p.path} name={p.name} all={all} at={i} className="handed-pic" />)}
    </div>
  )
}

function Files({ files: given }: { files: FileRef[] }) {
  const pictures = given.filter(showsInline)
  const files = given.filter((f) => !pictures.includes(f))
  return (
    <div className="handed-files">
      {pictures.length > 0 && <HandedImages files={pictures} />}
      {files.map((f) => {
        const path = `/api/files?path=${encodeURIComponent(f.path)}`
        return (
          <div key={f.path} className="handed">
            <FileIcon size={22} />
            <div className="grow col min0"><span className="ellipsis title-s">{f.name}</span><span className="small muted">{bytes(f.size)} · {f.path}</span></div>
            {openPreview.can(f) && <Button size="s" onClick={() => openPreview(f, path)}><Eye /> Open</Button>}
            <Button size="s" onClick={() => store.download(path, f.name)}><DownloadSimple /> Download</Button>
          </div>
        )
      })}
    </div>
  )
}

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

export function ChatRow({ item, busy, engines, live, local }: { item: ChatItem; busy: boolean; engines: EngineInfo[]; live: boolean; local?: OutboxMsg }) {
  const proposals = useStore((s) => s.proposals)
  const asks = useStore((s) => s.asks)
  const sessions = useStore((s) => s.sessions)
  switch (item.type) {
    case 'user':
      if (item.purpose === 'routine') return <RoutineRun item={item} />
      if (item.purpose === 'reminder') return <ReminderRun item={item} />
      if (item.purpose === 'compact') return <div className="center-note"><ArrowsClockwise /> {item.state === 'queued' ? 'Compact queued: after this turn' : item.state === 'cancelled' ? 'Compact not run (stopped)' : 'Compacting the context'}</div>
      if (item.purpose === 'switch') {
        const to = engines.find((e) => e.id === item.meta?.to)?.name ?? item.meta?.to ?? 'another agent'
        return <div className="center-note"><ArrowsLeftRight /> {item.state === 'queued' ? `Moving to ${to} after this turn` : item.state === 'cancelled' ? `Move to ${to} cancelled (stopped)` : `Handing over to ${to}`}</div>
      }
      if (item.purpose === 'result' || item.purpose === 'prompt') return <FromChat item={item} />
      return <UserBubble item={item} busy={busy} local={local} />
    case 'text':
      return item.role === 'thought' ? <Thought text={item.text} /> : <StreamedReply itemKey={item.key} text={item.text} live={live} />
    case 'tool':
      return <ToolCard item={item} />
    case 'plan':
      return (
        <div className="plan-card">
          <div className="title-s">Plan</div>
          {item.entries.map((e, i) => <div key={i} className={`plan-entry ${e.status}`}><span className="mark">{e.status === 'completed' ? '✓' : e.status === 'in_progress' ? '→' : '○'}</span>{e.content}</div>)}
        </div>
      )
    case 'approval':
      return <ApprovalCard approval={item.approval} engines={engines} compact />
    case 'chats':
      return <ChatChips chats={item.chats} />
    case 'files':
      return <Files files={item.files} />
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
      if (pending) return <AskCard ask={pending} engines={engines} inChat />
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

function StreamedReply({ itemKey, text, live }: { itemKey: string; text: string; live: boolean }) {
  const shown = useSmoothText(text, live)
  const streaming = live || shown.length < text.length
  // A finished reply takes margin notes (Notes.tsx): its parts carry ids, the reply its timeline key.
  return <div className="reply" data-item={streaming ? undefined : itemKey}><Markdown text={shown} live={streaming} notes={!streaming} /></div>
}
