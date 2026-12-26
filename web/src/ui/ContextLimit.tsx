/**
 * Settings > Agents: how much context an agent's chats use before the agent compacts them (Claude Code only; the
 * server decides who has one). The chats' context ring shows the same number. The app has it in `ui/ProfilesSettings.kt`.
 */
import { useEffect, useRef, useState } from 'react'
import { store, useStore } from '../lib/store'
import { tokensShort } from '../lib/format'
import type { AgentStatus } from '../lib/models'
import { Button, Slider } from './kit'

const STEP = 50_000

export function useAgents() {
  const [agents, setAgents] = useState<AgentStatus[]>([])
  const load = () => store.api.call<{ agents: AgentStatus[] }>('GET', '/api/agents').then((r) => setAgents(r.agents)).catch(() => {})
  useEffect(() => { void load() }, [])
  const waiting = agents.some((a) => a.context_limit?.waiting)
  useEffect(() => {
    if (!waiting) return
    const timer = setInterval(load, 5000)
    return () => clearInterval(timer)
  }, [waiting])
  return { agents, changed: (one: AgentStatus) => setAgents((all) => all.map((a) => (a.engine === one.engine ? one : a))) }
}

export function ContextLimit({ agent, onChanged }: { agent: AgentStatus; onChanged: (a: AgentStatus) => void }) {
  const limit = agent.context_limit!
  const online = useStore((s) => s.connection.kind === 'online')
  const [value, setValue] = useState(limit.value)
  const pending = useRef<{ value: number | null; timer: ReturnType<typeof setTimeout> } | null>(null)
  useEffect(() => { if (!pending.current) setValue(limit.value) }, [limit.value])

  const save = () => {
    const p = pending.current
    if (!p) return
    clearTimeout(p.timer)
    pending.current = null
    store.api.call<AgentStatus>('PUT', `/api/agents/${agent.engine}/context-limit`, { body: { limit: p.value } })
      .then(onChanged)
      .catch((e) => { setValue(limit.value); store.toast(`Context limit: ${e.message}`, { error: true }) })
  }
  const latest = useRef(save)
  latest.current = save
  useEffect(() => () => latest.current(), []) // leaving the page keeps the last pick

  // Saved once the slider rests: every save starts the agent's process again.
  const pick = (v: number | null) => {
    setValue(v ?? limit.default)
    if (pending.current) clearTimeout(pending.current.timer)
    pending.current = { value: v, timer: setTimeout(() => latest.current(), 700) }
  }

  return (
    <div className="context-limit">
      <Slider title={`${agent.name} context limit`} hint={`${agent.name} compacts a chat about 33k tokens before this. The context ring shows it too.`}
        value={value} min={limit.min} max={limit.max} step={STEP} format={tokensShort} disabled={!online || !!limit.override} onChange={pick} />
      <p className="small muted">
        {limit.override
          ? `Claude's own settings file sets ${limit.override.value ? tokensShort(limit.override.value) : 'its own limit'} (CLAUDE_CODE_AUTO_COMPACT_WINDOW under env), and that wins. Remove it there to set the limit here.`
          : limit.waiting
            ? `${agent.name} is working. The new limit starts when no ${agent.name} chat is working any more.`
            : `For all ${agent.name} chats, old and new, from their next message. No Krewd restart needed. A model with a smaller window keeps its own.`}
      </p>
      {!limit.override && value !== limit.default && <Button variant="text" size="s" disabled={!online} onClick={() => pick(null)}>Default ({tokensShort(limit.default)})</Button>}
    </div>
  )
}
