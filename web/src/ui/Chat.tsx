/**
 * One chat (the app's ChatScreen.kt): its title (which opens the agent's settings), the timeline, and the composer.
 * The view follows new output only while it is at the bottom; reading above, the reply grows without moving the
 * text you are on, and a button goes back to the latest.
 */
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { ArrowDown, ArrowLeft, CaretDown, DotsThree, PushPin, PushPinSlash, Trash, PencilSimple, EnvelopeSimple, Archive, X } from '@phosphor-icons/react'
import type { ConfigOption, Session } from '../lib/models'
import { isBusy, sideLabel, settingsSummary } from '../lib/models'
import { editKey, pipTabOf, store, useStore } from '../lib/store'
import { groupWork, type ChatItem } from '../lib/timeline'
import { AgentOptions, CrewPicker } from './AgentOptions'
import { Composer, draftSignature } from './Composer'
import { incoming, outgoing, plainRefs } from '../lib/refs'
import { readDraft } from '../lib/draft'
import { EditHead, Queue, canEdit, waitingRows, type UserItem } from './Queue'
import { CrewFace, faceOf, lookFor } from './CrewFace'
import { ChatRow } from './Rows'
import { NoteLayer, NoteTray } from './Notes'
import { BrowserPip } from './Pip'
import { SecretCard } from './Cards'
import { Button, IconButton, Menu, MenuItem, Popover, Segments, inPopover } from './kit'
import { goBack, navigate } from './nav'
import { isTouch, usePhone } from '../lib/device'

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
  const pipTab = useStore((s) => pipTabOf(s, s.sessions.find((x) => x.id === id)))
  const column = useRef<HTMLDivElement>(null)
  const phone = usePhone()
  const leave = () => { if (phone) goBack('/'); else navigate('/') }
  const [panel, setPanel] = useState(false)
  const [menu, setMenu] = useState(false)
  const [renaming, setRenaming] = useState(false)
  const scroller = useRef<HTMLDivElement>(null)
  const dock = useRef<HTMLDivElement>(null)
  const top = useRef<HTMLDivElement>(null)
  const [dockHeight, setDockHeight] = useState(120)
  const atBottom = useRef(true)
  const [showDown, setShowDown] = useState(false)

  useEffect(() => { store.openChat(id); setPanel(false); setMenu(false); atBottom.current = true }, [id])
  // The quick panel grows out of the top bar; a click anywhere else folds it back.
  useEffect(() => {
    if (!panel) return
    const down = (e: PointerEvent) => { if (!top.current?.contains(e.target as Node) && !inPopover(e.target)) setPanel(false) }
    document.addEventListener('pointerdown', down)
    return () => document.removeEventListener('pointerdown', down)
  }, [panel])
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
  useLayoutEffect(() => {
    const el = scroller.current
    if (el && atBottom.current) el.scrollTop = el.scrollHeight
  })
  useEffect(() => {
    const el = scroller.current
    if (!el) return
    const watch = new ResizeObserver(() => { if (atBottom.current) el.scrollTop = el.scrollHeight })
    watch.observe(el) // a phone's keyboard makes the view itself shorter
    if (el.firstElementChild) watch.observe(el.firstElementChild)
    return () => watch.disconnect()
  }, [chat?.loading])
  // The composer floats over the thread: the thread's end stays clear of it however tall it grows, and a view at
  // the bottom stays at the bottom while it grows.
  useEffect(() => {
    const el = dock.current
    if (!el) return
    const watch = new ResizeObserver(() => setDockHeight(el.offsetHeight))
    watch.observe(el)
    return () => watch.disconnect()
  }, [])
  useLayoutEffect(() => {
    const el = scroller.current
    if (el && atBottom.current) el.scrollTop = el.scrollHeight
  }, [dockHeight])
  const onScroll = () => {
    const el = scroller.current!
    atBottom.current = el.scrollHeight - el.scrollTop - el.clientHeight < 40
    setShowDown(!atBottom.current)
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
  const usage = session?.usage?.used !== undefined && session?.usage?.size ? { used: session.usage.used!, size: session.usage.size! } : null

  return (
    <div className="chat" onKeyDown={(e) => { if (e.key === 'Escape') { setPanel(false); setMenu(false) } }}>
      <div className={`chat-top${panel ? ' open' : ''}`} ref={top}>
      <header className="chat-head">
        {phone && <IconButton label="Back" onClick={leave}><ArrowLeft /></IconButton>}
        <button className="chat-title" onClick={() => setPanel(!panel)} aria-expanded={panel} disabled={!session}>
          {session && <CrewFace look={lookFor(session.engine, engines)} state={faceOf(session, live)} size={30} />}
          <span className="grow col min0">
            {renaming && session ? (
              <input
                className="rename" autoFocus defaultValue={session.title} maxLength={200}
                onClick={(e) => e.stopPropagation()}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') { const v = e.currentTarget.value.trim(); if (v) store.patchSession(session.id, { title: v }); setRenaming(false) }
                  if (e.key === 'Escape') setRenaming(false)
                }}
                onBlur={() => setRenaming(false)}
              />
            ) : <span className="title-m ellipsis">{session?.title ?? 'Chat'}{session && sideLabel(session) && <span className="tag">{sideLabel(session)}</span>}</span>}
            {session && <span className="small muted ellipsis">{subtitle(session, engine?.name ?? session.engine)}</span>}
          </span>
          {session && <CaretDown className={`caret${panel ? ' open' : ''}`} />}
        </button>
        <Popover open={menu && !!session} onClose={() => setMenu(false)} placement="down-end"
          trigger={<IconButton label="Chat menu" active={menu} onClick={() => setMenu(!menu)}><DotsThree weight="bold" /></IconButton>}>
          {session && (
            <Menu>
              <MenuItem icon={<PencilSimple />} onClick={() => { setMenu(false); setRenaming(true) }}>Rename</MenuItem>
              <MenuItem icon={session.pinned ? <PushPinSlash /> : <PushPin />} onClick={() => { setMenu(false); store.setPinned(id, !session.pinned) }}>{session.pinned ? 'Unpin' : 'Pin'}</MenuItem>
              <MenuItem icon={<EnvelopeSimple />} onClick={() => { setMenu(false); store.markUnread(id); leave() }}>Mark unread</MenuItem>
              <MenuItem icon={<Archive />} onClick={() => { setMenu(false); store.patchSession(id, { archived: !session.archived }) }}>{session.archived ? 'Unarchive' : 'Archive'}</MenuItem>
              <MenuItem icon={<Trash />} danger onClick={() => { setMenu(false); if (confirm(`Delete “${session.title}” and its chat?`)) { store.deleteSession(id); if (phone) leave() } }}>Delete</MenuItem>
            </Menu>
          )}
        </Popover>
        {!phone && <IconButton label="Close (back to the new task)" onClick={leave}><X /></IconButton>}
      </header>
      {panel && session && <QuickPanel session={session} options={options} onClose={() => setPanel(false)} />}
      </div>
      <div className="timeline" ref={scroller} onScroll={onScroll} style={{ paddingBottom: dockHeight + 32 }}>
        <div className="timeline-inner" ref={column}>
          <NoteLayer column={column} notes={editing ? editNotes : notes} noteKey={editing ? editKey(id) : id} />
          {session?.parent_id && (
            <button className="link-row" onClick={() => navigate(`/chat/${session.parent_id}`)}>↳ Side session of <b>{store.state.sessions.find((s) => s.id === session.parent_id)?.title ?? session.parent_title ?? 'a chat'}</b></button>
          )}
          {chat?.loading && <div className="muted center-note">Loading the chat…</div>}
          {chat?.error && <div className="notice error">Could not load the chat: {chat.error} <Button variant="text" onClick={() => { store.openChat(null).then(() => store.openChat(id)) }}>Try again</Button></div>}
          {shown.map((it) => (
            <ChatRow key={it.key} item={it} busy={busy} engines={engines} awaiting={awaiting.has(it.key)}
              live={busy && (it.type === 'work' ? it.key === lastKey : it.key === lastText)} />
          ))}
          {mineInChat.map((m) => (
            <ChatRow
              key={`local-${m.clientId}`}
              item={{ type: 'user', key: `local-${m.clientId}`, seq: 0, text: m.text, attachments: m.attachments.map((a) => ({ name: a.name, path: '', size: a.size })), tabs: [], clientId: m.clientId, state: m.state, meta: {}, chats: m.chats, notes: m.notes ?? [], voice: false }}
              busy={busy} engines={engines} live={false} local={m}
            />
          ))}
          {secrets.filter((a) => a.session_id === id).map((a) => <SecretCard key={a.id} ask={a} session={session} engines={engines} />)}
          {busy && live && <div className="working-line" title={live.activity}><span className="ellipsis shimmer">{live.activity}</span></div>}
        </div>
      </div>
      {pipTab && session && (
        <BrowserPip key={pipTab} chatId={id} tabId={pipTab} top={64} bottom={dockHeight} live={!!session.browser_view?.live}
          label={[engine?.name ?? session.engine, hostOf(session.browser_view?.url ?? '')].filter(Boolean).join(' · ')} />
      )}
      {showDown && <button className="down-btn" onClick={toBottom} title="Latest" style={{ bottom: dockHeight + 12 }}><ArrowDown weight="bold" /></button>}
      <div className="composer-dock" ref={dock}>
        {editing && edited && <Composer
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
            atBottom.current = true
            store.saveEdit(id, text, uploads, chats, editNotes.map((n, i) => ({ ...n, note: said[i] ?? n.note })), !!edited.passed)
          }}
        />}
        {/* Kept, out of sight, while a waiting message is edited: its text and running uploads stay. */}
        <div hidden={!!edited}><Composer
          onEditLast={() => { const last = [...queued].reverse().find(canEdit); if (last) void store.startEdit(id, last.item!) }}
          canSendEmpty={notes.length > 0}
          notes={noteTexts}
          head={!edited && (<>
            <Queue key={id} chatId={id} rows={queued} busy={busy} />
            <NoteTray chatId={id} notes={notes} />
          </>)}
          inject={inject}
          draftId={id}
          placeholder={busy ? 'Steer the agent…' : phone ? 'Reply' : 'Reply · @ adds a chat · / for commands'}
          autoFocus={!edited && !isTouch()}
          busy={busy}
          steering={steering}
          commands={session?.commands}
          context={usage}
          steps={busy ? live?.steps ?? null : null}
          excludeChat={id}
          onCompact={() => store.compact(id)}
          compactNative={session?.compact === 'native'}
          onStop={() => store.stop(id)}
          onSend={(text, uploads, chats, delivery, said) => {
            atBottom.current = true
            store.send(id, text, uploads, chats, delivery, notes.map((n, i) => ({ ...n, note: said[i] ?? n.note })))
            store.setNotes(id, [])
          }}
        /></div>
      </div>
    </div>
  )
}

/** The chat's agent and its settings (the app's ChatQuickPanel): changes apply from the agent's next step. */
function QuickPanel({ session, options, onClose }: { session: Session; options: ConfigOption[]; onClose: () => void }) {
  const engines = useStore((s) => s.engines)
  const [moveTo, setMoveTo] = useState<string | null>(null)
  const legacy = !options.some((o) => o.category === 'mode') ? session.modes?.availableModes ?? [] : []
  return (
    <div className="quick-panel">
      <div className="sheet-label">Agent</div>
      <CrewPicker engines={engines} selected={moveTo ?? session.engine} onPick={(e) => setMoveTo(e === session.engine ? null : e)} />
      {moveTo && (
        <div className="notice">
          Move this chat to {engines.find((e) => e.id === moveTo)?.name}? The current agent writes a handover first; the chat stays one chat.
          <div className="actions"><Button variant="text" onClick={() => setMoveTo(null)}>Cancel</Button><Button variant="primary" onClick={() => { store.switchEngine(session.id, moveTo); setMoveTo(null); onClose() }}>Move it</Button></div>
        </div>
      )}
      {options.length === 0 && legacy.length === 0 && <p className="muted small">The agent has not listed its settings for this chat yet.</p>}
      <AgentOptions
        options={options}
        selected={(o) => o.current}
        onPick={(o, v) => store.patchSession(session.id, { config: { [o.id]: v } })}
        autoApprove={!!session.auto_approve}
        onAutoApprove={(v) => store.patchSession(session.id, { auto_approve: v })}
      />
      {legacy.length > 0 && (
        <div className="option">
          <div className="sheet-label">Mode</div>
          <Segments label="Mode" options={legacy.map((m) => ({ id: m.id, label: m.name }))} value={session.mode} onChange={(mode) => store.patchSession(session.id, { mode })} />
        </div>
      )}
      {session.model_used && <div className="small muted">Last step ran on {session.model_used}</div>}
    </div>
  )
}
