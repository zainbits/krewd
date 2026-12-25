/**
 * A new task (the app's NewTaskSheet.kt), in the middle while no chat is open: pick the agent, its settings, write.
 * The agent's picks are remembered per agent on the server (`engine.<id>`, `last_engine`), so the phone and this
 * browser start alike. It also reviews an agent's proposal (a side session, sub-agent or message to another chat),
 * which only starts when sent from here or the phone.
 */
import { useEffect, useMemo, useState, useSyncExternalStore } from 'react'
import { ArrowLeft, BookmarkSimple, Plus, SlidersHorizontal, X } from '@phosphor-icons/react'
import type { ConfigOption, EngineInfo, Proposal } from '../lib/models'
import { settingsSummary } from '../lib/models'
import { store, useStore } from '../lib/store'
import { AgentOptions, CrewPicker } from './AgentOptions'
import { Composer } from './Composer'
import { CrewFace, faceOfEngine, lookFor } from './CrewFace'
import { goBack, navigate } from './nav'
import { isPhone, isTouch, usePhone } from '../lib/device'
import { Button, IconButton, Segments, ToggleRow } from './kit'

interface Ask { engine: string | null; proposal: Proposal | null; seq: number }
let ask: Ask = { engine: null, proposal: null, seq: 0 }
const listeners = new Set<() => void>()
const emit = () => listeners.forEach((f) => f())

/** Opens the new task for that agent (null: the last one used). */
export function askWith(engine: string | null) {
  ask = { engine, proposal: null, seq: ask.seq + 1 }
  emit()
  navigate(isPhone() ? '/new' : '/')
}

export function reviewProposal(p: Proposal) {
  ask = { engine: p.engine ?? null, proposal: p, seq: ask.seq + 1 }
  emit()
  navigate(isPhone() ? '/new' : '/')
}

interface Defaults { config: Record<string, string>; mode: string | null; auto_approve: boolean }

function defaultsOf(prefs: Record<string, any>, engine: string): Defaults {
  const d = prefs[`engine.${engine}`] ?? {}
  return { config: d.config ?? {}, mode: d.mode ?? null, auto_approve: !!d.auto_approve }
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
  const [showOptions, setShowOptions] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [returns, setReturns] = useState(!!a.proposal?.returns)
  const [words, setWords] = useState('')
  const [inject, setInject] = useState<{ text: string; n: number; replace: boolean } | null>(null)
  const saved: string[] = Array.isArray(prefs.saved_prompts) ? prefs.saved_prompts.filter((p: unknown) => typeof p === 'string') : []
  const proposal = a.proposal
  const phone = usePhone()

  useEffect(() => { setEngineId(a.engine ?? fallback); setReturns(!!a.proposal?.returns); setError(null) }, [a.seq]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { if (!engineId && fallback) setEngineId(fallback) }, [fallback, engineId])
  useEffect(() => { if (engineId) setPicks(defaultsOf(store.state.prefs, engineId)) }, [engineId])

  const engine: EngineInfo | undefined = engines.find((e) => e.id === engineId)
  const options = engine?.config_options ?? []
  const legacyModes = !options.some((o) => o.category === 'mode') ? engine?.modes?.availableModes ?? [] : []
  const selected = (o: ConfigOption) => picks.config[o.id] ?? o.current ?? null
  const summary = useMemo(() => {
    const opts = options.map((o) => ({ ...o, current: selected(o) }))
    return [settingsSummary(opts), picks.auto_approve ? 'Auto-approve' : null].filter(Boolean).join(' · ')
  }, [options, picks]) // eslint-disable-line react-hooks/exhaustive-deps
  const faces = Object.fromEntries(engines.map((e) => [e.id, faceOfEngine(e.id, sessions, live)]))

  const send = async (text: string, uploads: { id: string }[], chats: { id: string }[]) => {
    if (!engineId) return false
    setError(null)
    const config = Object.fromEntries(options.filter((o) => picks.config[o.id] !== undefined).map((o) => [o.id, picks.config[o.id]]))
    try {
      if (proposal) {
        const r = await store.sendProposal(proposal, proposal.kind === 'prompt' ? { text } : {
          text, title: proposal.title || undefined, engine: engineId, config, mode: picks.mode ?? undefined, returns, chats: chats.map((c) => ({ id: c.id })),
        })
        ask = { engine: null, proposal: null, seq: ask.seq + 1 }
        emit()
        if (r.result_id) navigate(`/chat/${r.result_id}`, phone)
        return true
      }
      const s = await store.newTask({
        text, engine: engineId, config, ...(picks.mode ? { mode: picks.mode } : {}), auto_approve: picks.auto_approve,
        attachments: uploads.map((u) => u.id), chats: chats.map((c) => ({ id: c.id })), client_id: crypto.randomUUID(),
      })
      void store.setPref(`engine.${engineId}`, { config: picks.config, mode: picks.mode, auto_approve: picks.auto_approve, cursor: prefs[`engine.${engineId}`]?.cursor ?? null })
      void store.setPref('last_engine', engineId)
      navigate(`/chat/${s.id}`, phone) // on a phone Back goes to the list, not to an empty new task
      return true
    } catch (e) {
      setError((e as Error).message)
      return false
    }
  }

  if (!engines.length) return <div className="center-empty muted">No agents yet: add one in engines.toml on the server.</div>

  return (
    <div className="new-task">
      {phone && <IconButton label="Back" className="page-back" onClick={() => goBack('/')}><ArrowLeft /></IconButton>}
      <div className="new-task-inner">
        <div className="new-hero">
          {engine && <CrewFace look={lookFor(engine.id, engines)} state={faces[engine.id] ?? 'idle'} size={72} />}
          <h1>{proposal ? (proposal.kind === 'prompt' ? `Message to ${proposal.target_title ?? 'another chat'}` : proposal.returns ? 'A sub-agent, proposed' : 'A side session, proposed') : 'What should the krewd do?'}</h1>
          {proposal && <Button variant="text" onClick={() => { ask = { engine: null, proposal: null, seq: ask.seq + 1 }; emit() }}><X /> Not now</Button>}
        </div>
        {proposal?.kind !== 'prompt' && (
          <>
            <CrewPicker engines={engines} selected={engineId} onPick={setEngineId} faces={faces} />
            {engine?.problem && <div className="notice error">{engine.problem}</div>}
            <button className="settings-line" onClick={() => setShowOptions(!showOptions)}>
              <SlidersHorizontal />
              <span className="grow ellipsis">{summary || 'Agent settings'}</span>
              <span className="muted small">{showOptions ? 'Hide' : 'Change'}</span>
            </button>
            {showOptions && engine && (
              <div className="options-panel">
                {options.length === 0 && legacyModes.length === 0 && <p className="muted small">The agent has not listed its settings yet (it is being started).</p>}
                <AgentOptions
                  options={options}
                  selected={selected}
                  onPick={(o, v) => setPicks((p) => ({ ...p, config: { ...p.config, [o.id]: v } }))}
                  autoApprove={picks.auto_approve}
                  onAutoApprove={(v) => setPicks((p) => ({ ...p, auto_approve: v }))}
                />
                {legacyModes.length > 0 && (
                  <div className="option">
                    <div className="sheet-label">Mode</div>
                    <Segments label="Mode" options={legacyModes.map((m) => ({ id: m.id, label: m.name }))} value={picks.mode ?? engine.modes?.currentModeId}
                      onChange={(mode) => setPicks((p) => ({ ...p, mode }))} />
                  </div>
                )}
              </div>
            )}
            {proposal && proposal.kind !== 'prompt' && (
              <ToggleRow title="Send replies back" hint="A sub-agent: each reply it finishes goes back to the chat that proposed it" checked={returns} onChange={setReturns} />
            )}
          </>
        )}
        {error && <div className="notice error">{error}</div>}
        <Composer
          key={proposal ? `proposal-${proposal.id}` : 'new'}
          draftId={proposal ? `proposal-${proposal.id}` : 'new'}
          initialText={proposal?.text}
          placeholder={proposal ? 'The proposed message (edit it, then Send)' : 'Ask Krewd… (@ attaches a chat)'}
          autoFocus={!isTouch()}
          commands={engine?.commands}
          sendLabel={proposal ? 'Send it' : 'Start the task'}
          onSend={(text, uploads, chats) => send(text, uploads, chats)}
          inject={proposal ? null : inject}
          onWords={setWords}
        />
        {!proposal && (
          <div className="saved-prompts">
            <div className="sheet-label"><BookmarkSimple /> Saved prompts{saved.length === 0 && <span className="muted"> · none yet</span>}</div>
            <div className="saved-prompt-row">
              {saved.map((p) => (
                <span key={p} className="saved-prompt" title={p}>
                  <button className="saved-prompt-text ellipsis" onClick={() => setInject((i) => ({ text: p, n: (i?.n ?? 0) + 1, replace: true }))}>{p.split('\n')[0]}</button>
                  <button className="saved-prompt-remove" aria-label="Remove this saved prompt" title="Remove" onClick={() => void store.removePrompt(p)}><X /></button>
                </span>
              ))}
              <button className="saved-prompt save" disabled={!words || saved.includes(words)} onClick={() => void store.savePrompt(words)}><Plus /> Save this</button>
            </div>
          </div>
        )}
        <p className="fine center">Runs on your server, with its terminal and browser.{phone ? '' : ' Enter sends, Shift+Enter adds a line.'}</p>
      </div>
    </div>
  )
}
