/**
 * One chat (the app's ChatScreen.kt): the timeline, and over it the message box with the agent's pill, whose panel holds
 * all settings (BottomPanel.tsx). There is no top bar: Back and the title come in on scrolling up (ChatTop.tsx).
 * The view follows new output only while it is at the bottom; reading above, neither the reply nor the message box
 * growing moves the text you are on, and a button goes back to the latest.
 */
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { ArrowDown } from '@phosphor-icons/react'
import type { Session } from '../lib/models'
import { isBusy, settingsSummary } from '../lib/models'
import { cardTime, heavyBefore } from '../lib/board'
import { linkedChats, linkedSummary } from '../lib/linked'
import { editKey, store, useStore } from '../lib/store'
import { pipOf } from '../lib/pip'
import { groupWork, type ChatItem } from '../lib/timeline'
import { useChatPlan, PlanWarning } from './PlanMeter'
import { BottomPanel, ChatPanel, useBottomSlot } from './BottomPanel'
import { StagePill } from './BoardDialogs'
import { ChatTop, useChatTop } from './ChatTop'
import { Composer, draftSignature, type ComposerHandle } from './Composer'
import { AgentPill, LinkedPill, pillWords, type BoxSize } from './MessageBox'
import { askSide } from './NewTask'
import { openProjects } from './Projects'
import { incoming, outgoing, plainRefs } from '../lib/refs'
import { readDraft } from '../lib/draft'
import { EditHead, Queue, canEdit, waitingRows, type UserItem } from './Queue'
import { ChatWaits } from './Waits'
import { faceOf, lookFor } from './CrewFace'
import { ChatRow } from './Rows'
import { NoteLayer, NoteTray } from './Notes'
import { BrowserPip } from './Pip'
import { SecretCard } from './Cards'
import { Button, Dialog, TextField, cx } from './kit'
import { goBack, navigate } from './nav'
import { isTouch, usePhone } from '../lib/device'

/** "Claude Code · Sonnet 5.5 · High · Ask first": the agent pill's tooltip, and how a screen reader says it. */
function subtitle(s: Session, engineName: string): string {
  const opts = s.config_options ?? []
  const mode = opts.find((o) => o.category === 'mode')
  const modeName = mode?.options.find((c) => c.value === mode.current)?.name ?? s.modes?.availableModes?.find((m) => m.id === s.mode)?.name
  const approvals = s.auto_approve ? 'Auto-approve' : !modeName || modeName.toLowerCase() === 'default' ? 'Ask first' : modeName
  return [engineName, settingsSummary(opts), approvals].filter(Boolean).join(' · ')
}

const hostOf = (url: string) => { try { return new URL(url).host.replace(/^www\./, '') } catch { return '' } }

export function Chat({ id }: { id: string }) {
  const chat = useStore((s) => s.chat)
  const session = useStore((s) => s.sessions.find((x) => x.id === id))
  const engines = useStore((s) => s.engines)
  const sessions = useStore((s) => s.sessions)
  const outbox = useStore((s) => s.outbox)
  const live = useStore((s) => s.live[id])
  const noteMap = useStore((s) => s.notes)
  const notes = useMemo(() => noteMap[id] ?? [], [noteMap, id])
  const noteTexts = useMemo(() => notes.map((n) => n.note ?? ''), [notes])
  // A waiting message being edited here: the composer shows its own draft and notes, the chat's stay as they are.
  const editing = useStore((s) => s.edits[id])
  const editNotes = useMemo(() => noteMap[editKey(id)] ?? [], [noteMap, id])
  const editTexts = useMemo(() => editNotes.map((n) => n.note ?? ''), [editNotes])
  const secrets = useStore((s) => s.secrets)
  const pipFold = useStore((s) => s.pipFolds[id])
  const goneTabs = useStore((s) => s.goneTabs)
  // On the board: the card this is the chat of, and the heavy card that changes to it would wait for.
  const card = useStore((s) => s.cards.find((c) => c.session_id === id))
  const board = useStore((s) => s.board)
  const heavyRef = heavyBefore(board, card)
  const heavyCard = useStore((s) => s.cards.find((c) => c.id === heavyRef?.id))
  const column = useRef<HTMLDivElement>(null)
  const phone = usePhone()
  const leave = () => { if (phone) goBack('/'); else navigate('/') }
  const [renaming, setRenaming] = useState(false)
  const box = useRef<ComposerHandle>(null)
  const editBox = useRef<ComposerHandle>(null)
  const slot = useBottomSlot(() => (editBox.current ?? box.current)?.focus())
  const plan = useChatPlan(session?.engine, session?.status === 'running', slot.panel === 'agent')
  const [size, setSize] = useState<BoxSize>('auto')
  const sizeBefore = useRef<BoxSize>('auto')
  const full = size === 'full'
  const chatTop = useChatTop(slot.inUse || (phone && full))
  const scroller = useRef<HTMLDivElement>(null)
  const dock = useRef<HTMLDivElement>(null)
  const frame = useRef<HTMLDivElement>(null)
  const [pipBottom, setPipBottom] = useState(120)
  const atBottom = useRef(true)
  const [showDown, setShowDown] = useState(false)

  useEffect(() => {
    store.openChat(id)
    atBottom.current = true
    setSize('auto')
    slot.close()
    chatTop.reset()
  }, [id]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    const seen = () => store.markSeen()
    window.addEventListener('focus', seen)
    document.addEventListener('visibilitychange', seen)
    return () => { window.removeEventListener('focus', seen); document.removeEventListener('visibilitychange', seen) }
  }, [])

  const all: ChatItem[] = chat?.id === id ? chat.items : []
  // The owner's messages queued for the running turn are not in the chat yet: they wait inside the composer, from
  // the moment they are sent (a queued message still in the outbox too). Steered ones go straight into the chat.
  // One the owner edits (state editing) waits for them, also after the turn it was queued behind.
  const waiting = useMemo(() => all.filter((it): it is UserItem =>
    it.type === 'user' && !it.purpose && !!it.waits && (it.state === 'queued' || it.state === 'steering' || it.state === 'editing')), [all])
  const items = useMemo(() => (waiting.length ? all.filter((it) => !waiting.includes(it as any)) : all), [all, waiting])
  const [inject, setInject] = useState<{ text: string; n: number } | null>(null)
  const busy = session ? isBusy(session) : false
  const parks = !!heavyRef && !busy
  const left = parks && heavyCard ? cardTime(heavyCard, board?.times) : null
  const saving = useMemo(() => outbox.filter((m) => m.sessionId === id && m.edits), [outbox, id])
  const mine = useMemo(() => outbox.filter((m) => m.sessionId === id && !m.edits &&
    (m.state !== 'stored' || !all.some((it) => it.type === 'user' && it.clientId === m.clientId))), [outbox, id, all])
  const mineWaiting = mine.filter((m) => m.delivery === 'queue' && m.state !== 'failed')
  const mineInChat = mine.filter((m) => !mineWaiting.includes(m))
  const queued = waitingRows(waiting, [...saving, ...mineWaiting])
  const edited = editing && waiting.find((m) => m.messageId === editing.messageId)
  // The message being edited is not waiting any more (sent or removed from another device): its words are kept.
  const editGone = !!editing && chat?.id === id && !!chat.fresh && !edited
  useEffect(() => {
    if (!editGone) return
    const d = readDraft(editKey(id))
    const names = outgoing(d.text, d.uploads, d.chats, editTexts)
    store.returnNotes(id, editNotes.map((n, i) => ({ ...n, note: plainRefs(names.notes[i], names.uploads, names.chats) })))
    const text = plainRefs(names.text, names.uploads, names.chats)
    if (text) setInject({ text, n: Date.now() })
    store.endEdit(id)
    store.toast('That message no longer waits. Your changed text is in the message box.')
  }, [editGone]) // eslint-disable-line react-hooks/exhaustive-deps
  const wasSigned = useMemo(() => {
    if (!edited) return ''
    const back = incoming(edited.text, edited.attachments, edited.chats, edited.notes.map((n) => n.note ?? ''), (_f, i) => `file-${i}-kept`)
    return draftSignature(outgoing(back.text, edited.attachments.map((f, i) => ({ id: f.path, key: back.keys[i] })), edited.chats, back.notes))
  }, [edited])
  const editChanged = !!edited && (editNotes.length !== edited.notes.length || editNotes.some((n, i) => n.quote !== edited.notes[i].quote)
    || editing!.tabs.length !== edited.tabs.length)
  const cancelEdit = (steer: boolean) => { void store.cancelEdit(id, steer) }
  // What is drawn: each run of tool calls is one row (groupWork).
  const shown = useMemo(() => groupWork(items), [items])
  const lastKey = shown[shown.length - 1]?.key
  // Edits waiting for the owner's OK: the approval card under them shows the change, so the edit's own card folds.
  const awaiting = useMemo(() => new Set(items.flatMap((it) =>
    it.type === 'approval' && it.approval.status === 'pending' && it.approval.tool?.tool_call_id ? [`tool-${it.approval.tool.tool_call_id}`] : [])), [items])
  const lastText = useMemo(() => {
    for (let i = items.length - 1; i >= 0; i--) {
      const it = items[i]
      if (it.type === 'text' && it.role === 'assistant') return it.key
      if (it.type === 'user' && !it.purpose) return null
    }
    return null
  }, [items])

  // Follow the bottom only while there.
  const follow = () => {
    const el = scroller.current
    if (!el || !atBottom.current) return
    el.scrollTop = el.scrollHeight
    chatTop.settled(el)
  }
  useLayoutEffect(follow)
  const blocker = card?.state === 'needs' ? card.blocker : null
  const focused = useRef<string | null>(null)
  useLayoutEffect(() => {
    if (!blocker?.id || blocker.kind === 'secret' || chat?.loading || focused.current === blocker.id) return
    const key = (blocker.kind === 'approval' ? 'approval-' : 'ask-') + blocker.id
    const row = document.getElementById(key)
    if (row && scroller.current?.contains(row)) {
      focused.current = blocker.id
      atBottom.current = false
      row.scrollIntoView({ block: 'center' })
    }
  }, [blocker, chat?.loading, shown])
  useEffect(() => {
    const el = scroller.current
    if (!el) return
    const watch = new ResizeObserver(follow)
    watch.observe(el) // a phone's keyboard makes the view itself shorter
    if (el.firstElementChild) watch.observe(el.firstElementChild)
    return () => watch.disconnect()
  }, [chat?.loading])
  // The message box (with the panel under it) floats over the thread: the thread's end stays clear of it however tall
  // it grows (`--dock`), and a view at the end stays there. At full height it only covers the thread.
  useLayoutEffect(() => {
    const el = dock.current
    if (!el || full) return
    let still: ReturnType<typeof setTimeout> | undefined
    const fit = () => {
      frame.current?.style.setProperty('--dock', `${el.offsetHeight}px`)
      follow()
      clearTimeout(still)
      still = setTimeout(() => setPipBottom(el.offsetHeight), 200)
    }
    fit()
    const watch = new ResizeObserver(fit)
    watch.observe(el)
    return () => { watch.disconnect(); clearTimeout(still) }
  }, [full])
  const onScroll = () => {
    const el = scroller.current!
    atBottom.current = el.scrollHeight - el.scrollTop - el.clientHeight < 40
    setShowDown(!atBottom.current)
    chatTop.scrolled(el)
  }
  const toBottom = () => {
    const el = scroller.current!
    atBottom.current = true
    el.scrollTo({ top: el.scrollHeight, behavior: 'smooth' })
  }

  if (!session && chat && !chat.loading && store.state.phase === 'ready') {
    return <div className="center-empty"><p className="muted">This chat is not here any more.</p><Button onClick={() => navigate('/', phone)}>Back to Krewd</Button></div>
  }
  const engine = engines.find((e) => e.id === session?.engine)
  const steering = !!engine?.steering
  const options = session?.config_options ?? []
  const linked = session ? linkedChats(session, sessions) : []
  const linkedNow = linkedSummary(linked)
  const pip = pipOf(session?.browser_view, pipFold, goneTabs)
  const parent = session?.parent_id ? sessions.find((s) => s.id === session.parent_id)?.title ?? session.parent_title ?? 'Parent chat' : null
  const openLinked = () => { if (linkedNow?.single) navigate(`/chat/${linkedNow.single.session.id}`); else slot.open('chat') }

  const resize = (to: BoxSize) => {
    if (to === 'mini') { sizeBefore.current = size; slot.clear() }
    // Full height is for writing: with the keyboard, unless the panel is open.
    if (to === 'full' && !slot.inUse) (editBox.current ?? box.current)?.focus()
    setSize(to)
  }
  const boxProps = {
    size, onSize: resize, onReopen: () => setSize(sizeBefore.current), title: session?.title ?? 'Chat', onWriting: slot.writing,
    linked: linkedNow && <LinkedPill linked={linkedNow} engines={engines} quiet onClick={openLinked} />,
  }
  const sent = () => { atBottom.current = true; setSize('auto'); slot.close() }

  const pill = () => {
    if (!session) return undefined
    const face = faceOf(session, live)
    const context = session.usage?.used !== undefined && session.usage.size ? Math.min(1, session.usage.used / session.usage.size) : null
    const steps = live?.steps ? (live.steps === 1 ? '1 step' : `${live.steps} steps`) : ''
    const [main, rest] = !busy ? pillWords(engine?.name ?? session.engine, options, (o) => o.current, !!session.auto_approve)
      : face === 'needs' ? ['Needs you', ''] : ['Working', steps]
    const about = [subtitle(session, engine?.name ?? session.engine), busy && `${main} ${rest}`.trim(), context !== null && `context ${Math.floor(context * 100)}% used`]
    return <AgentPill look={lookFor(session.engine, engines)} face={face} main={main} rest={rest} context={context} busy={busy && face !== 'needs'}
      open={!!slot.panel} label={about.filter(Boolean).join(', ')} onClick={() => slot.toggle('agent')} />
  }
  // On a computer the panel is a card over everything, dialogs too: it closes before one opens.
  const overPanel = () => { if (!phone) slot.close() }
  const panel = session && (
    <BottomPanel slot={slot}>
      {(tab) => <ChatPanel plan={plan} tab={tab} onTab={slot.open} session={session} linked={linked} onLeave={leave}
        onRename={() => { overPanel(); setRenaming(true) }} onProject={() => { overPanel(); openProjects({ what: 'pick', chat: id }) }} onSideSession={() => askSide(session)} />}
    </BottomPanel>
  )

  return (
    <div className={cx('chat', full && 'box-full', slot.inUse && 'in-use')} ref={frame}>
      <ChatTop shown={chatTop.shown && !full} title={session?.title ?? 'Chat'} parent={parent} end={card && <StagePill card={card} page />} phone={phone} panelOpen={!!slot.panel} onBack={leave}
        onTitle={session ? () => slot.open('chat') : undefined} onParent={() => navigate(`/chat/${session!.parent_id}`)} />
      <div className="timeline" ref={scroller} onScroll={onScroll} data-parent={parent ? '' : undefined}>
        <div className="timeline-inner" ref={column}>
          <NoteLayer column={column} notes={editing ? editNotes : notes} noteKey={editing ? editKey(id) : id} />
          {chat?.loading && <div className="muted center-note">Loading the chat…</div>}
          {chat?.error && <div className="notice error">Could not load the chat: {chat.error} <Button variant="text" onClick={() => { store.openChat(null).then(() => store.openChat(id)) }}>Try again</Button></div>}
          {shown.map((it) => (
            <ChatRow key={it.key} item={it} busy={busy} engines={engines} awaiting={awaiting.has(it.key)}
              last={it.key === lastKey} live={busy && (it.type === 'work' ? it.key === lastKey : it.key === lastText)} />
          ))}
          {mineInChat.map((m) => (
            <ChatRow
              key={`local-${m.clientId}`}
              item={{ type: 'user', key: `local-${m.clientId}`, seq: 0, text: m.text, attachments: m.attachments.map((a) => ({ name: a.name, path: '', size: a.size })), tabs: [], clientId: m.clientId, state: m.state, meta: {}, chats: m.chats, notes: m.notes ?? [], voice: false, at: m.state === 'stored' ? new Date(m.created).toISOString() : undefined }}
              busy={busy} engines={engines} live={false} local={m}
            />
          ))}
          {secrets.filter((a) => a.session_id === id).map((a) => <SecretCard key={a.id} ask={a} session={session} engines={engines} />)}
          {busy && live && <div className="working-line" title={live.activity}><span className="ellipsis shimmer">{live.activity}</span></div>}
        </div>
      </div>
      {pip && session && (
        <BrowserPip key={id} chatId={id} pip={pip} top={parent ? 104 : 64} bottom={pipBottom} live={!!session.browser_view?.live}
          label={[engine?.name ?? session.engine, hostOf(session.browser_view?.url ?? '')].filter(Boolean).join(' · ')} />
      )}
      {showDown && !full && <button className="down-btn" onClick={toBottom} title="Latest"><ArrowDown weight="bold" /></button>}
      <div className="composer-dock" ref={dock}>
      <div className="dock-stack">
        {!phone && panel}
        {blocker && !blocker.id && ['question', 'review'].includes(blocker.kind) && !full &&
          <div className="notice" style={{ maxHeight: '20vh', overflow: 'auto', whiteSpace: 'pre-wrap' }}>{blocker.text}</div>}
        {linkedNow && !full && <LinkedPill linked={linkedNow} engines={engines} onClick={openLinked} />}
        {!slot.panel && size === 'auto' && <PlanWarning plan={plan} open={() => slot.open('agent')} />}
        {editing && edited && <div className="dock-box"><Composer
          {...boxProps}
          handle={editBox}
          extras={counts(editNotes.length, 0)}
          key={editing.messageId}
          draftId={editKey(id)}
          canSendEmpty={editNotes.length > 0 || editing.tabs.length > 0}
          notes={editTexts}
          head={<>
            <EditHead chatId={id} place={waiting.indexOf(edited) + 1} of={waiting.length} passed={!!edited.passed} busy={busy} tabs={editing.tabs} onCancel={() => cancelEdit(!!edited.passed)} />
            <NoteTray chatId={editKey(id)} notes={editNotes} label={editNotes.length === 1 ? 'goes with this message' : 'go with this message'} />
          </>}
          edit={{ was: wasSigned, changed: editChanged, passed: !!edited.passed,
            onCancel: (changed) => { if (!edited.passed && (!changed || confirm('Leave the message as it was? Your changes are lost.'))) cancelEdit(false) } }}
          placeholder="The message"
          autoFocus={!isTouch()}
          commands={session?.commands}
          excludeChat={id}
          onSend={(text, uploads, chats, _delivery, said) => {
            sent()
            store.saveEdit(id, text, uploads, chats, editNotes.map((n, i) => ({ ...n, note: said[i] ?? n.note })), !!edited.passed)
          }}
        /></div>}
        {/* Kept, out of sight, while a waiting message is edited: its text and running uploads stay. */}
        <div className="dock-box" hidden={!!edited}><Composer
          {...boxProps}
          handle={box}
          pill={pill()}
          extras={counts(notes.length, queued.length)}
          onEditLast={() => { const last = [...queued].reverse().find(canEdit); if (last) void store.startEdit(id, last.item!) }}
          canSendEmpty={notes.length > 0}
          notes={noteTexts}
          head={!edited && (<>
            <ChatWaits chatId={id} />
            <Queue key={id} chatId={id} rows={queued} busy={busy} />
            <NoteTray chatId={id} notes={notes} />
          </>)}
          inject={inject}
          draftId={id}
          placeholder={busy ? 'Steer the agent…' : phone ? 'Reply to Krewd · @ adds a chat' : 'Reply · @ adds a chat · / for commands'}
          autoFocus={!edited && !isTouch()}
          busy={busy}
          steering={steering}
          commands={session?.commands}
          excludeChat={id}
          onStop={() => store.stop(id)}
          choices={parks ? [{ id: 'now', label: 'Now', hint: 'Start it beside the running card' }, { id: 'free', label: 'When free', main: true, hint: 'First in line' }] : undefined}
          choiceNote={parks ? `“${heavyRef!.title}” is running${left ? ` for ${left} more` : ''}. This goes first in line after it, or start it now beside it.` : undefined}
          onSend={(text, uploads, chats, delivery, said) => {
            sent()
            // Two ways to send ([choices]): what was picked is when it goes, not how it reaches a running turn.
            const when = delivery === 'now' || delivery === 'free' ? delivery : null
            store.send(id, text, uploads, chats, when ? null : delivery, notes.map((n, i) => ({ ...n, note: said[i] ?? n.note })), when)
            store.setNotes(id, [])
          }}
        /></div>
      </div>
      {phone && panel}
      </div>
      {renaming && session && <RenameDialog title={session.title} onClose={() => setRenaming(false)} onSave={(title) => { setRenaming(false); void store.patchSession(id, { title }) }} />}
    </div>
  )
}

/** What waits besides the text, for the minimised bar. */
const counts = (notes: number, waiting: number) => [notes > 0 && (notes === 1 ? '1 note' : `${notes} notes`), waiting > 0 && `${waiting} waiting`].filter((x) => x !== false)

/** The chat's title, typed by the owner. Once renamed, the agent no longer retitles the chat. */
function RenameDialog({ title, onClose, onSave }: { title: string; onClose: () => void; onSave: (title: string) => void }) {
  const [value, setValue] = useState(title)
  const next = value.trim()
  const ok = !!next && next !== title
  return (
    <Dialog title="Rename chat" className="rename-dialog" onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); if (ok) onSave(next) }}>
        <TextField label="Title" value={value} maxLength={200} autoFocus onFocus={(e) => e.currentTarget.select()} onChange={setValue} />
        <div className="actions"><Button variant="text" onClick={onClose}>Cancel</Button><Button variant="primary" submit disabled={!ok}>Save</Button></div>
      </form>
    </Dialog>
  )
}
