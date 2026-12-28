/**
 * Settings > Plan usage (`/settings/usage`, the app's PlanUsageScreen.kt): how much of each agent's subscription limits
 * (5-hour, weekly...) is used. Only an agent on its sign-in account has them; its own usage command answers (Claude
 * Code `/usage`, Codex `/status`) and the page shows that answer as the agent wrote it (Markdown).
 */
import { useEffect, useState } from 'react'
import { ArrowClockwise, ArrowLeft } from '@phosphor-icons/react'
import { store } from '../lib/store'
import { Markdown } from './Markdown'
import { navigate } from './nav'
import { Button, IconButton } from './kit'

/** One agent's plan usage (`GET /api/usage`). */
interface AgentUsage {
  engine: string
  name: string
  state: 'ok' | 'profile' | 'signed_out' | 'none' | 'error'
  text?: string
  command?: string
  profile?: string
  /** Whose limits these are, for an agent that can have several accounts (Codex). */
  account?: string | null
  error?: string
  checked_at?: string
}

// The last answer, kept while the page is closed: it shows at once when the page opens again, while Krewd checks.
let last: AgentUsage[] | null = null

export function PlanUsage() {
  const [agents, setAgents] = useState<AgentUsage[] | null>(last)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<string | null>(null)

  // A check starts each agent's own process, so it may take a few seconds. The server keeps answers a minute and
  // checks again at most every 10 s, so Check again is cheap to repeat.
  const load = async (refresh: boolean) => {
    setLoading(true)
    try {
      const res = await store.api.call<{ agents: AgentUsage[] }>('GET', `/api/usage${refresh ? '?refresh=true' : ''}`, { timeoutMs: 150_000 })
      last = res.agents
      setAgents(res.agents)
      setError(null)
    } catch (e) {
      setError((e as Error).message || 'Request failed')
    }
    setLoading(false)
  }
  useEffect(() => { void load(false) }, [])

  return (
    <div className="page">
      <div className="page-inner">
        <div className="routine-head">
          <IconButton label="Back to Settings" onClick={() => navigate('/settings')}><ArrowLeft /></IconButton>
          <h1 className="grow">Plan usage</h1>
          {loading ? <span className="spinner" /> : <IconButton label="Check again" onClick={() => void load(true)}><ArrowClockwise /></IconButton>}
        </div>
        <p className="small muted">
          How much of each agent's plan limits is used, in the agent's own words. Only an agent on its sign-in account has
          plan limits; one on a profile is billed by its gateway. Checking costs no tokens.
        </p>
        {error && (
          <div className="card">
            <p className="small error-ink">Could not check: {error}</p>
            <Button disabled={loading} onClick={() => void load(false)}>Try again</Button>
          </div>
        )}
        {agents === null && loading && <div className="card muted">Asking the agents… this takes a few seconds.</div>}
        {agents?.length === 0 && <div className="card muted">No agents are set up.</div>}
        {agents?.map((a) => <AgentCard key={a.engine} agent={a} />)}
      </div>
    </div>
  )
}

function AgentCard({ agent }: { agent: AgentUsage }) {
  const checked = checkedAt(agent.checked_at)
  const line = (() => {
    switch (agent.state) {
      case 'ok': return [agent.account, agent.command && `From its ${agent.command}`, checked].filter(Boolean).join(' · ')
      case 'profile': return `Runs on ${agent.profile ? `the ${agent.profile} profile` : 'a profile'}: billed by that gateway, so no plan limits. Switch it to its sign-in account in the phone app (Settings > Agents) to see them.`
      case 'signed_out': return 'Not signed in. Sign in from the phone app (Settings > Agents) to see its plan limits.'
      case 'none': return ['This agent has no usage command, so Krewd cannot ask it.', checked].filter(Boolean).join(' · ')
      default: return [agent.error || 'The check failed.', checked].filter(Boolean).join(' · ')
    }
  })()
  return (
    <div className="card">
      <h2 className="title-s">{agent.name}</h2>
      {line && <p className={`small ${agent.state === 'error' ? 'error-ink' : 'muted'}`}>{line}</p>}
      {agent.text && <Markdown text={agent.text} />}
    </div>
  )
}

/** "Checked at 23:41" in this computer's time zone; null when unknown. */
function checkedAt(iso?: string): string | null {
  if (!iso) return null
  const d = new Date(iso)
  return Number.isNaN(d.getTime()) ? null : `Checked at ${d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}`
}
