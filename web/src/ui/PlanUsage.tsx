import { useEffect, useRef, useState } from 'react'
import { ArrowClockwise, ArrowLeft } from '@phosphor-icons/react'
import { store, useStore } from '../lib/store'
import { windowName, type PlanWindow } from '../lib/planMeter'
import { ResetCountdown } from './PlanMeter'
import { Markdown } from './Markdown'
import { CrewFace, lookFor } from './CrewFace'
import { navigate } from './nav'
import { Button, IconButton } from './kit'
import './planUsage.css'

interface Account {
  id: string
  email?: string
  active: boolean
  expired: boolean
  logged_in: boolean | null
  plan?: string
  usage?: { windows: PlanWindow[] } | null
}

interface AgentUsage {
  engine: string
  name: string
  state: 'ok' | 'profile' | 'signed_out' | 'none' | 'error'
  text?: string
  profile?: string
  account?: string | null
  accounts?: Account[]
  windows?: PlanWindow[]
  error?: string
  checked_at?: string
}

let last: AgentUsage[] | null = null

export function PlanUsage() {
  const [agents, setAgents] = useState(last)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState(false)
  const request = useRef<AbortController | null>(null)
  const online = useStore(s => s.connection.kind === 'online')
  const load = async (refresh: boolean) => {
    if (request.current) return
    const controller = request.current = new AbortController()
    setLoading(true)
    setError(false)
    try {
      const res = await store.api.call<{ agents: AgentUsage[] }>('GET', refresh ? '/api/usage?refresh=true' : '/api/usage',
        { timeoutMs: 150_000, retry: false, signal: controller.signal })
      if (controller.signal.aborted) return
      last = res.agents
      setAgents(res.agents)
    } catch {
      if (!controller.signal.aborted) setError(true)
    } finally {
      if (!controller.signal.aborted) {
        request.current = null
        setLoading(false)
      }
    }
  }
  useEffect(() => {
    let closed = false
    queueMicrotask(() => { if (!closed) void load(false) })
    return () => { closed = true; request.current?.abort(); request.current = null }
  }, [])

  return <div className="page"><div className="page-inner usage-page">
    <div className="routine-head">
      <IconButton label="Back to Settings" onClick={() => navigate('/settings')}><ArrowLeft /></IconButton>
      <h1 className="grow">Plan usage</h1>
      <Button disabled={loading || !online} icon={loading ? <span className="spinner" /> : <ArrowClockwise />}
        onClick={() => void load(true)}>Refresh</Button>
    </div>
    <p role="status" className={'small ' + (error || !online ? 'error-ink' : 'muted')}>
      {!online ? 'Offline' : error ? 'Refresh failed' : loading ? 'Checking usage…' :
        agents?.length ? 'Usage since each limit last reset' : 'No agents available'}
      {(error || !online) && agents?.length ? ' · Showing previous report' : ''}
    </p>
    {agents?.map(a => <AgentCard key={a.engine} agent={a} />)}
  </div></div>
}

function stamp(value?: string | null) {
  if (!value || !Number.isFinite(Date.parse(value))) return null
  return new Date(value).toLocaleString(undefined, { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' })
}

function Bars({ windows }: { windows: PlanWindow[] }) {
  return windows.map(w => <div className={'quota-row' + (w.used_percent >= 85 ? ' near' : '')} key={w.minutes}>
    <div>{windowName(w.minutes)} <ResetCountdown window={w} /><b>{w.used_percent}% used</b></div>
    <progress max={100} value={w.used_percent} aria-label={windowName(w.minutes) + ' usage'} />
    <span className="small muted">{stamp(w.resets_at) ? 'Resets ' + stamp(w.resets_at) : 'Reset unknown'}</span>
  </div>)
}

function AgentCard({ agent: a }: { agent: AgentUsage }) {
  const engines = useStore(s => s.engines)
  const look = lookFor(a.engine, engines)
  const checked = stamp(a.checked_at)
  const note = a.state === 'profile' ? 'Billed by ' + (a.profile || 'the gateway')
    : a.state === 'signed_out' ? 'Signed out' : a.state === 'none' ? 'No usage command available'
    : a.state === 'error' ? a.error || 'Could not check usage'
    : !a.accounts?.length && !a.windows?.length ? 'No plan limits reported' : ''
  return <div className={'card usage-card ' + look.body}>
    <div className="usage-title"><CrewFace look={look} state="idle" size={40} animate={false} />
      <div><h2 className="title-s">{a.name}</h2>{checked && <span className="small muted">Checked {checked}</span>}</div>
    </div>
    {a.accounts?.length ? a.accounts.map(account => <section key={account.id}>
      <div>{[account.email || 'Sign-in account', account.plan?.replace(/^./, c => c.toUpperCase())].filter(Boolean).join(' · ')}
        {account.active && <b className="small">Active</b>}</div>
      {account.expired || account.logged_in === false ? <span className="small muted">Signed out</span>
        : account.usage?.windows.length ? <Bars windows={account.usage.windows} /> : <span className="small muted">Limits unavailable</span>}
    </section>) : <>{a.account && <span>{a.account}</span>}<Bars windows={a.windows ?? []} /></>}
    {note && <p className="small muted">{note}</p>}
    {a.text && <details key={a.account}><summary>Full report</summary><Markdown text={a.text} /></details>}
  </div>
}
