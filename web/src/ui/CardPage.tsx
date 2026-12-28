/**
 * A card's page (`/board/<id>`, the app's CardScreen.kt): the owner's idea, the prompt its agent gets with what the
 * manager guessed, the plan, and the talk with the manager. A card with a chat has its page too (from the chat's or the
 * card's menu); there the words are fixed.
 */
import { useEffect, useRef, useState, type ReactNode } from 'react'
import { ArrowBendLeftUp, ArrowLeft } from '@phosphor-icons/react'
import { cardTime, planWords, toCheck, type BoardCard } from '../lib/board'
import { clearDraft, readDraft, saveDraft } from '../lib/draft'
import { isTouch } from '../lib/device'
import { shortAge } from '../lib/format'
import { segments } from '../lib/refs'
import { store, useStore } from '../lib/store'
import { CardChips } from './Board'
import { MANAGER_LOOK, ProjectPick, StagePill, TextDialog, openBoard, startCard, useStarting } from './BoardDialogs'
import { CrewFace } from './CrewFace'
import { Markdown } from './Markdown'
import { OwnText, SentFiles } from './Rows'
import { goBack, navigate } from './nav'
import { Button, Chip, TextField, cx } from './kit'

export function CardPage({ id }: { id: string }) {
  const card = useStore((s) => s.cards.find((c) => c.id === id))
  const online = useStore((s) => s.connection.kind === 'online')
  const times = useStore((s) => s.board?.times)
  const from = useStore((s) => s.sessions.find((x) => x.id === card?.from_chat?.id)?.title)
  const [editing, setEditing] = useState<'title' | 'prompt' | null>(null)
  if (!card) return <div className="center-empty"><p className="muted">{online ? 'This card is not on the board any more.' : 'The card shows once Krewd is connected.'}</p><Button onClick={() => navigate('/board', true)}>Back to the board</Button></div>
  const open = !card.session_id
  const files = card.files ?? []
  const placed = segments(card.idea).flatMap((p) => ('kind' in p && p.kind === 'file' ? [p.n] : []))
  const rest = files.filter((_, n) => !placed.includes(n))
  const time = card.stage === 'assigned' ? cardTime(card, times) : null
  const plan = [card.line, time && (time === 'next' ? 'Next in line' : `Starts ${time}`)].filter(Boolean).join(' · ')
  return (
    <div className="card-page">
      <div className="card-scroll"><div className="card-inner">
        <div className="card-page-top">
          <button type="button" className="float-pill round glass" aria-label="Back" title="Back" onClick={() => goBack('/board')}><ArrowLeft /></button>
          <span className="grow" />
          <StagePill card={card} page={false} />
        </div>
        <h1><button type="button" title="Rename" disabled={!online} onClick={() => setEditing('title')}>{card.title}</button></h1>
        <CardChips card={card} page />
        <div className="card-controls">
          <ProjectPick project={card.project ?? null} none="No project" onPick={(project) => void store.editCard(card.id, { project })} />
          <Chip className={cx('card-control', card.urgent && 'urgent')} disabled={!online} onClick={() => void store.editCard(card.id, { urgent: !card.urgent })}>{card.urgent ? 'Urgent' : 'Mark urgent'}</Chip>
        </div>

        {card.from_chat && <button type="button" className="link-row card-from" onClick={() => navigate(`/chat/${card.from_chat!.id}`)}><ArrowBendLeftUp /> Added in <b className="ellipsis">{from ?? card.from_chat.title}</b></button>}

        <Part title={card.from_chat ? 'The idea' : 'Your idea'} action={open && <Button variant="text" size="s" disabled={!online} onClick={() => openBoard({ what: 'idea', id: card.id })}>Edit</Button>}>
          {card.idea && <OwnText text={card.idea} files={files} chats={NO_CHATS} />}
          {rest.length > 0 && <SentFiles files={rest} />}
        </Part>

        <Part title="Prompt for the agent" action={open && card.prompt != null && <Button variant="text" size="s" disabled={!online} onClick={() => setEditing('prompt')}>Edit</Button>}>
          {card.prompt != null ? <Markdown text={card.prompt} />
            : card.prompt_state === 'own' ? <p>Your idea, exactly as you wrote it.</p>
              : <p className="muted">{card.stage === 'backlog' ? 'Written when you assign it and sweep the board. A full prompt starts exactly as you wrote it.' : 'Sweep the board: the manager reads your idea and writes the prompt.'}</p>}
          {card.guessed?.trim() && <div className="card-guessed"><CrewFace look={MANAGER_LOOK} state="idle" size={26} label="The manager" /><span className={toCheck(card) ? 'needs-words' : 'muted'}>I guessed: {card.guessed}</span></div>}
        </Part>

        {card.planned_at && <Part title="Plan"><b>{planWords(card)}</b>{plan && <p className="muted">{plan}</p>}</Part>}

        {!!card.thread?.length && <>
          <div className="part-head"><h2>You and the manager</h2></div>
          <div className="card-thread">{card.thread.map((n, i) => <div key={i} className={cx('thread-note', n.by === 'owner' && 'mine')}>{n.text}<span className="small">{shortAge(n.at)}</span></div>)}</div>
        </>}
      </div></div>
      <Foot key={card.id} card={card} online={online} />
      {editing === 'title' && <TextDialog title="Rename the card" label="Title" initial={card.title} onClose={() => setEditing(null)} onSave={(title) => { setEditing(null); void store.editCard(card.id, { title }) }} />}
      {editing === 'prompt' && <TextDialog title="Prompt" label="What the agent gets" initial={card.prompt ?? ''} rows={12} onClose={() => setEditing(null)}
        // It stays open when the server did not take it: the words are only here.
        onSave={async (prompt) => { if (await store.editCard(card.id, { prompt })) setEditing(null) }} />}
    </div>
  )
}

const NO_CHATS: never[] = []

function Part({ title, action, children }: { title: string; action?: ReactNode; children: ReactNode }) {
  return <section><div className="part-head"><h2>{title}</h2>{action}</div><div className="card-part">{children}</div></section>
}

/** Under the page: write to the manager, and the one next step. */
function Foot({ card, online }: { card: BoardCard; online: boolean }) {
  const key = `card-reply-${card.id}`
  const [replying, setReplying] = useState(!!card.asks)
  const [text, setText] = useState(() => readDraft(key).text)
  const [busy, setBusy] = useState(false)
  const starting = useStarting(card.id)
  const field = useRef<HTMLInputElement & HTMLTextAreaElement>(null)
  // Opened by a press: ready to write. A page with a question waits for the owner to read it first.
  const pressed = useRef(false)
  useEffect(() => { if (replying && pressed.current) field.current?.focus() }, [replying])
  const write = (t: string) => { setText(t); if (t) saveDraft(key, { text: t, uploads: [], chats: [] }); else clearDraft(key) }
  const run = async (f: () => Promise<unknown>) => { setBusy(true); try { return await f() } finally { setBusy(false) } }
  const send = async () => {
    if (!text.trim() || busy || !online) return
    if (await run(() => store.replyCard(card.id, text.trim()))) { write(''); setReplying(false) }
  }
  if (replying) {
    return (
      <div className="card-foot"><div className="card-reply glass" onKeyDown={(e) => {
        if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing && !isTouch()) { e.preventDefault(); void send() }
        if (e.key === 'Escape') setReplying(false)
      }}>
        <TextField ref={field} rows={2} value={text} aria-label="Your reply" placeholder={card.asks ? 'Answer the manager…' : 'Tell the manager what to change…'} onChange={write} />
        <div className="actions"><Button variant="text" onClick={() => setReplying(false)}>Close</Button><Button variant="primary" disabled={!online || busy || !text.trim()} onClick={() => void send()}>{busy ? 'Sending…' : 'Send'}</Button></div>
      </div></div>
    )
  }
  const next = card.session_id ? <Button variant="primary" size="l" onClick={() => navigate(`/chat/${card.session_id}`)}>Open its chat</Button>
    : card.stage === 'backlog' ? <Button variant="primary" size="l" disabled={!online} onClick={() => void store.moveCard(card.id, 'assigned')}>Assign</Button>
      : toCheck(card) ? <Button variant="primary" size="l" disabled={!online || busy} onClick={() => void run(async () => { if (await store.approveCard(card.id)) goBack('/board') })}>OK, it can start</Button>
        : card.stage === 'assigned' ? <Button variant="primary" size="l" disabled={!online || starting} onClick={() => void startCard(card.id)}>{starting ? 'Starting…' : 'Start now'}</Button> : null
  return <div className="card-foot"><Button size="l" disabled={!online} onClick={() => { pressed.current = true; setReplying(true) }}>Reply</Button>{next}</div>
}
