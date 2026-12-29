import { useEffect, useState } from 'react'
import { lowWindow, resetTime, windowName, type Meter, type PlanWindow } from '../lib/planMeter'
import { store, useStore } from '../lib/store'
import './planMeter.css'

export function useChatPlan(engine: string | undefined, running: boolean, open: boolean) {
  const online = useStore(s => s.connection.kind === 'online')
  const [reading, setReading] = useState<{ engine: string; meter: Meter }>()
  const [expanded, setExpanded] = useState(false)
  const [now, setNow] = useState(Date.now)
  useEffect(() => { if (!open) setExpanded(false) }, [open])
  useEffect(() => { setExpanded(false) }, [engine])
  useEffect(() => {
    if (!online || !engine) { setReading(undefined); return }
    let timer: ReturnType<typeof setTimeout> | undefined
    let request: AbortController | undefined
    async function check(id: string) {
      clearTimeout(timer)
      request?.abort()
      if (document.hidden) return
      const controller = request = new AbortController()
      try {
        const meter = await store.api.call<Meter>('GET', `/api/usage/${encodeURIComponent(id)}/meter`,
          { timeoutMs: 100000, signal: controller.signal, retry: false })
        if (controller.signal.aborted) return
        setReading({ engine: id, meter })
        setNow(Date.now())
        if (meter.state !== 'hidden' && (open || running)) timer = setTimeout(() => void check(id), 90000)
      } catch {
        // Offline or an older server: never show a stale allowance.
        if (!controller.signal.aborted) setReading(undefined)
      }
    }
    const visibility = () => void check(engine)
    visibility()
    document.addEventListener('visibilitychange', visibility)
    return () => {
      request?.abort()
      clearTimeout(timer)
      document.removeEventListener('visibilitychange', visibility)
    }
  }, [engine, online, open, running])
  useEffect(() => {
    if (!expanded) return
    setNow(Date.now())
    const tick = setInterval(() => setNow(Date.now()), 30000)
    return () => clearInterval(tick)
  }, [expanded])
  const meter = reading && reading.engine === engine && reading.meter.state !== 'hidden' ? reading.meter : undefined
  return { meter, expanded, setExpanded, now }
}

export type ChatPlan = ReturnType<typeof useChatPlan>
const tone = (w?: PlanWindow) => !w || w.used_percent < 85 ? '' : w.used_percent >= 100 ? 'empty' : 'low'
const percent = (w?: PlanWindow) => w ? `${100 - w.used_percent}%` : '—'
const period = (w?: PlanWindow) => !w ? 'unknown' : w.minutes === 10080 ? 'week' : 'short'

function Arc({ w, start, sweep }: { w?: PlanWindow; start: number; sweep: number }) {
  const point = (a: number) => `${20 + 17 * Math.cos(a * Math.PI / 180)} ${20 + 17 * Math.sin(a * Math.PI / 180)}`
  const path = `M${point(start)} A17 17 0 ${Math.abs(sweep) > 180 ? 1 : 0} ${sweep > 0 ? 1 : 0} ${point(start + sweep)}`
  return <g className={period(w)} fill="none" stroke="var(--arc)" strokeWidth="3.5" strokeLinecap="round">
    <path d={path} opacity=".26" />
    {w && w.used_percent < 100 && <path d={path} pathLength="100" strokeDasharray={`${100 - w.used_percent} 100`} />}
  </g>
}

export function PlanRing({ plan }: { plan: ChatPlan }) {
  if (!plan.meter) return null
  const windows = plan.meter.windows
  const [first, second] = windows
  const description = windows.map(w => `${windowName(w.minutes)} ${percent(w)} left`).join(', ') || 'Limits unavailable'
  return <button type="button" className="plan-ring" aria-label={`Plan usage. ${description}`} aria-expanded={plan.expanded}
    onClick={() => plan.setExpanded(!plan.expanded)}>
    <svg viewBox="0 0 40 40" width="38" height="38" aria-hidden="true">
      {second ? <>
        <Arc w={first} start={206.8} sweep={126.4} />
        <Arc w={second} start={184.8} sweep={-189.6} />
        {tone(second) && <circle className={tone(second)} cx="20" cy="37" r="2.6" fill="currentColor" />}
      </> : <Arc w={first} start={-90} sweep={359.95} />}
    </svg>
    <b className={tone(first)}>{percent(first)}</b>
  </button>
}

export function PlanDetails({ plan }: { plan: ChatPlan }) {
  if (!plan.meter) return null
  const windows = plan.meter.windows
  return <div className={'plan-fold' + (plan.expanded ? ' expanded' : '')} aria-hidden={!plan.expanded}>
    <div><div className="plan-limits">
      {!windows.length && <span>Limits unavailable</span>}
      {windows.map(w => {
        const reset = resetTime(w, plan.now)
        return <div key={w.minutes} className={period(w)}>
          <div><i />{windowName(w.minutes)}<b className={tone(w)}>{percent(w)} left</b></div>
          <div className="plan-bar"><div style={{ width: percent(w) }} /></div>
          {reset ? <>Resets {reset.time}<span>{reset.left}</span></> : 'Reset unknown'}
        </div>
      })}
    </div></div>
  </div>
}

export function PlanWarning({ plan, open }: { plan: ChatPlan; open: () => void }) {
  const limit = lowWindow(plan.meter?.windows ?? [], Date.now())
  if (!limit) return null
  const reset = resetTime(limit, Date.now())
  return <button type="button" className={'plan-warning ' + tone(limit)} onClick={() => { open(); plan.setExpanded(true) }}>
    {windowName(limit.minutes)} {limit.used_percent === 100 ? 'limit reached' : `· ${percent(limit)} left`}{reset && ` · Resets ${reset.time}`}
  </button>
}
