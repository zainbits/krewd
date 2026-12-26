/**
 * A new task (the app's NewTaskSheet.kt): a message box that starts small and grows with the text, only the text scrolling
 * once there is no more room, and one row under it: +, the agent with its settings (BottomPanel.tsx), Send. On a phone
 * it is a sheet over the Krewd list (/new); on a larger screen it stands in the middle while no chat is open. Saved
 * prompts show while the message is empty.
 *
 * The agent's picks are remembered per agent on the server (`engine.<id>`, `last_engine`), so the phone and this
 * browser start alike. The same box starts a side session of a chat (from that chat's panel), and sends an agent's
 * proposal (a side session, sub-agent or message to another chat) as the owner edits it: it only starts from here or
 * the phone.
 */
import { useEffect, useRef, useState, useSyncExternalStore } from 'react'
import { BookmarkSimple, X } from '@phosphor-icons/react'
import type { ConfigOption, EngineInfo, Proposal, Session } from '../lib/models'
import { settingsSummary } from '../lib/models'
import { store, useStore } from '../lib/store'
import { BottomPanel, TaskPanel, useBottomSlot } from './BottomPanel'
import { Composer, type ComposerHandle } from './Composer'
import { CrewFace, faceOfEngine, lookFor } from './CrewFace'
import { AgentPill, pillWords } from './MessageBox'
import { goBack, navigate } from './nav'
import { isPhone, isTouch, usePhone } from '../lib/device'
import { ENTER } from '../lib/shortcuts'
import { Button, IconButton, Segments, TextField, ToggleRow, useLongPress } from './kit'

/** What is asked for: a task for [engine] (null: the last one used), a [proposal] to review, or a side session of [parent]. */
interface Ask { engine: string | null; proposal: Proposal | null; parent: Session | null; seq: number }
let ask: Ask = { engine: null, proposal: null, parent: null, seq: 0 }
const listeners = new Set<() => void>()
const setAsk = (next: Partial<Ask>) => {
  ask = { engine: null, proposal: null, parent: null, ...next, seq: ask.seq + 1 }
  listeners.forEach((f) => f())
}
const start = (next: Partial<Ask>) => { setAsk(next); navigate(isPhone() ? '/new' : '/') }

/** Opens the new task for that agent (null: the last one used). */
export const askWith = (engine: string | null) => start({ engine })
export const reviewProposal = (proposal: Proposal) => start({ engine: proposal.engine ?? null, proposal })
export const askSide = (parent: Session) => start({ engine: parent.engine, parent })

interface Defaults { config: Record<string, string>; mode: string | null; auto_approve: boolean }

function defaultsOf(prefs: Record<string, any>, engine: string): Defaults {
  const d = prefs[`engine.${engine}`] ?? {}
  return { config: d.config ?? {}, mode: d.mode ?? null, auto_approve: !!d.auto_approve }
}

/** One saved prompt: a tap puts it into the box; held (or its X, with a mouse) it goes. */
function SavedPrompt({ text, onPick }: { text: string; onPick: () => void }) {
  const remove = () => void store.removePrompt(text)
  const hold = useLongPress(remove)
  return (
    <span className="saved-prompt" title={text}>
      <button className="saved-prompt-text ellipsis" onClick={onPick} {...(isTouch() ? hold : {})}>{text.replace(/\n/g, ' ')}</button>
      {!isTouch() && <button className="saved-prompt-remove" aria-label="Remove this saved prompt" title="Remove" onClick={remove}><X /></button>}
    </span>
  )
}

export function NewTask() {
  const a = useSyncExternalStore((f) => { listeners.add(f); return () => listeners.delete(f) }, () => ask)
  const engines = useStore((s) => s.engines)
  const prefs = useStore((s) => s.prefs)
  const sessions = useStore((s) => s.sessions)
  const live = useStore((s) => s.live)
  const fallback = (prefs.last_engine && engines.some((e) => e.id === prefs.last_engine) ? prefs.last_engine : engines.find((e) => e.default)?.id) ?? engines[0]?.id ?? null
  const [engineId, setEngineId] = useState<string | null>(a.engine ?? fallback)
  const [picks, setPicks] = useState<Defaults>({ config: {}, mode: null, auto_approve: false })
  const [error, setError] = useState<string | null>(null)
  const [returns, setReturns] = useState(!!a.proposal?.returns)
  const [title, setTitle] = useState(a.proposal?.title ?? '')
  const [words, setWords] = useState('')
  const [inject, setInject] = useState<{ text: string; n: number; replace: boolean } | null>(null)
  const saved: string[] = Array.isArray(prefs.saved_prompts) ? prefs.saved_prompts.filter((p: unknown) => typeof p === 'string') : []
  const { proposal, parent } = a
  const plain = !proposal && !parent
  const promptOnly = proposal?.kind === 'prompt'
  const phone = usePhone()
  const box = useRef<ComposerHandle>(null)
  const slot = useBottomSlot(() => box.current?.focus())

  useEffect(() => { setEngineId(a.engine ?? fallback); setReturns(!!a.proposal?.returns); setTitle(a.proposal?.title ?? ''); setError(null) }, [a.seq]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { if (!engineId && fallback) setEngineId(fallback) }, [fallback, engineId])
  useEffect(() => { if (engineId) setPicks(defaultsOf(store.state.prefs, engineId)) }, [engineId])

  const engine: EngineInfo | undefined = engines.find((e) => e.id === engineId)
  const options = engine?.config_options ?? []
  const legacyModes = !options.some((o) => o.category === 'mode') ? engine?.modes?.availableModes ?? [] : []
  const selected = (o: ConfigOption) => picks.config[o.id] ?? o.current ?? null
  /** The chat this is about: the side session's parent, or the chat whose agent proposed it. It goes along by itself. */
  const about = parent?.title ?? sessions.find((s) => s.id === proposal?.session_id)?.title ?? proposal?.session_title ?? 'this chat'

  const close = () => {
    if (!plain) setAsk({})
    if (phone) goBack('/')
  }

  const send = async (text: string, uploads: { id: string }[], chats: { id: string }[]) => {
    if (!engineId) return false
    setError(null)
    const config = Object.fromEntries(options.filter((o) => picks.config[o.id] !== undefined).map((o) => [o.id, picks.config[o.id]]))
    try {
      if (proposal) {
        const r = await store.sendProposal(proposal, promptOnly ? { text, returns } : {
          text, title: title.trim() || undefined, engine: engineId, config, mode: picks.mode ?? undefined, returns, chats: chats.map((c) => ({ id: c.id })),
        })
        setAsk({})
        if (r.result_id) navigate(`/chat/${r.result_id}`, phone)
        else if (phone) goBack('/')
        return true
      }
      const s = await store.newTask({
        text, engine: engineId, config, ...(picks.mode ? { mode: picks.mode } : {}), auto_approve: picks.auto_approve,
        ...(parent ? { parent_id: parent.id, returns } : {}),
        attachments: uploads.map((u) => u.id), chats: chats.map((c) => ({ id: c.id })), client_id: crypto.randomUUID(),
      })
      void store.setPref(`engine.${engineId}`, { config: picks.config, mode: picks.mode, auto_approve: picks.auto_approve, cursor: prefs[`engine.${engineId}`]?.cursor ?? null })
      void store.setPref('last_engine', engineId)
      if (parent) setAsk({})
      navigate(`/chat/${s.id}`, phone) // on a phone Back goes to the list, not to an empty new task
      return true
    } catch (e) {
      setError((e as Error).message)
      return false
    }
  }

  if (!engines.length) return <div className="center-empty muted">No agents yet: add one in engines.toml on the server.</div>

  const heading = parent ? `Side session of ${about}`
    : !proposal ? 'New task'
      : `${about} proposes ${promptOnly ? `a message to ${proposal.target_title ?? 'another chat'}` : proposal.returns ? 'a sub-agent' : 'a side session'}`
  const settings = [settingsSummary(options.map((o) => ({ ...o, current: selected(o) }))), picks.auto_approve ? 'Auto-approve' : null].filter(Boolean).join(' · ')
  const [main, rest] = pillWords(engine?.name ?? 'Agent', options, selected, picks.auto_approve)
  const kept = saved.includes(words)
  const bookmark = plain && (
    <IconButton label={kept ? 'Saved as a prompt' : 'Save as a prompt'} disabled={!words || kept} onClick={() => void store.savePrompt(words)}><BookmarkSimple weight={kept ? 'fill' : 'regular'} /></IconButton>
  )
  const panel = (
    <BottomPanel slot={slot}>
      {() => (
        <TaskPanel engines={engines} engine={engine} onEngine={setEngineId} options={options} selected={selected}
          onPick={(o, v) => setPicks((p) => ({ ...p, config: { ...p.config, [o.id]: v } }))}
          autoApprove={picks.auto_approve} onAutoApprove={(v) => setPicks((p) => ({ ...p, auto_approve: v }))}
          modes={legacyModes.length > 0 && (
            <div className="option">
              <div className="sheet-label">Mode</div>
              <Segments label="Mode" options={legacyModes.map((m) => ({ id: m.id, label: m.name }))} value={picks.mode ?? engine?.modes?.currentModeId}
                onChange={(mode) => setPicks((p) => ({ ...p, mode }))} />
            </div>
          )} />
      )}
    </BottomPanel>
  )
  const draftId = proposal ? `proposal-${proposal.id}` : parent ? `side-${parent.id}` : 'new'
  const content = (
    <>
      {!plain && (
        <div className="ask-more">
          <p className="small muted">{promptOnly ? `It goes to that chat as a message from ${about}, after its current turn.` : `A fresh chat. “${about}” is attached to its first message, so it can look things up there.`}</p>
          {proposal && !promptOnly && <TextField label="Title" value={title} maxLength={200} onChange={setTitle} />}
          <ToggleRow title={promptOnly ? `Send its reply back to ${about}` : `Send ${proposal ? 'the reply' : 'replies'} back to ${about}`} checked={returns} onChange={setReturns}
            hint={returns ? (promptOnly ? 'Its reply comes back there by itself' : 'A sub-agent: each reply it finishes comes back') : promptOnly ? 'Nothing comes back' : 'A side session: nothing comes back'} />
        </div>
      )}
      <Composer
        key={draftId}
        handle={box}
        sheet
        draftId={draftId}
        initialText={proposal?.text}
        placeholder={promptOnly ? 'The message' : !plain ? 'What should it do?' : 'What should Krewd do? @ adds a chat'}
        // A phone's keyboard comes only for a tap: not when the page was opened at this address.
        autoFocus={!isTouch() || a.seq > 0}
        commands={engine?.commands}
        sendLabel={promptOnly ? 'Send the message' : plain ? 'Start the task' : returns ? 'Start the sub-agent' : 'Start the side session'}
        onSend={(text, uploads, chats) => send(text, uploads, chats)}
        inject={proposal ? null : inject}
        onWords={setWords}
        onWriting={slot.writing}
        lead={proposal && <Button variant="text" onClick={() => { void store.dismissProposal(proposal); close() }}>Dismiss</Button>}
        aside={!phone && bookmark}
        pill={!promptOnly && engine && (
          <AgentPill look={lookFor(engine.id, engines)} face={faceOfEngine(engine.id, sessions, live)} main={main} rest={rest} open={!!slot.panel}
            label={[engine.name, settings].filter(Boolean).join(' · ')} onClick={() => slot.toggle('agent')} />
        )}
        below={<>
          {plain && !words && saved.length > 0 && (
            <div className="saved-prompts">{saved.map((p) => <SavedPrompt key={p} text={p} onPick={() => setInject((i) => ({ text: p, n: (i?.n ?? 0) + 1, replace: true }))} />)}</div>
          )}
          {!promptOnly && engine?.problem && <div className="notice error">{engine.problem}</div>}
          {error && <div className="notice error">{error}</div>}
        </>}
      />
    </>
  )

  if (phone) {
    return (
      <div className="task-scrim" onClick={(e) => { if (e.target === e.currentTarget) close() }}>
        <div className="task-sheet glass" role="dialog" aria-label={heading}>
          <div className="task-head"><span className="title-m grow two-lines">{heading}</span>{bookmark}<IconButton label="Close" onClick={close}><X /></IconButton></div>
          {content}
          {panel}
        </div>
      </div>
    )
  }
  return (
    <div className="new-task">
      <div className="new-task-inner">
        <div className="new-hero">
          {engine && <CrewFace look={lookFor(engine.id, engines)} state={faceOfEngine(engine.id, sessions, live)} size={72} />}
          <h1>{plain ? 'What should the krewd do?' : heading}</h1>
          {!plain && <Button variant="text" onClick={close}><X /> Not now</Button>}
        </div>
        {panel}
        <div className="task-box">{content}</div>
        <p className="fine center">Runs on your server, with its terminal and browser. {ENTER} sends, Shift+{ENTER} adds a line.</p>
      </div>
    </div>
  )
}
