import { useEffect, useState } from 'react'
import { resetTime, windowName, type Meter, type PlanWindow } from '../lib/planMeter'
import { store } from '../lib/store'
import './planMeter.css'

export function useChatPlan(chat: string, engine: string | undefined, open: boolean) {
  const [reading, setReading] = useState<{ chat: string; engine: string; meter: Meter }>()
  const [expanded, setExpanded] = useState(false)
  useEffect(() => {
    setExpanded(false)
    setReading(undefined)
    if (!open || !engine || store.state.connection.kind !== 'online') return
    const controller = new AbortController()
    // React StrictMode can clean up a mount immediately. Only the surviving opening issues a request.
    queueMicrotask(async () => {
      if (controller.signal.aborted) return
      try {
        const meter = await store.api.call<Meter>('GET', `/api/usage/${encodeURIComponent(engine)}/meter`,
          { timeoutMs: 100000, signal: controller.signal, retry: false })
        if (!controller.signal.aborted) setReading({ chat, engine, meter })
      } catch {
        if (!controller.signal.aborted) setReading(undefined)
      }
    })
    return () => controller.abort()
  }, [chat, engine, open])
  const meter = open && reading?.chat === chat && reading.engine === engine && reading.meter.state !== 'hidden'
    ? reading.meter : undefined
  return { meter, expanded, setExpanded }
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

/** A local clock only. Wake on the next displayed minute change and stop at reset. */
export function ResetCountdown({ window: w }: { window: PlanWindow }) {
  const [now, setNow] = useState(Date.now)
  const at = Date.parse(w.resets_at ?? '')
  useEffect(() => {
    if (!Number.isFinite(at)) return
    let timer: ReturnType<typeof setTimeout>
    function tick() {
      clearTimeout(timer)
      if (document.hidden) return
      const current = Date.now()
      setNow(current)
      if (at > current) timer = setTimeout(tick, (at - current - 1) % 60000 + 1)
    }
    tick()
    document.addEventListener('visibilitychange', tick)
    return () => {
      clearTimeout(timer)
      document.removeEventListener('visibilitychange', tick)
    }
  }, [at])
  const reset = resetTime(w, now)
  return reset ? <span className="small muted">{reset.left}</span> : null
}

export function PlanDetails({ plan }: { plan: ChatPlan }) {
  if (!plan.meter) return null
  const windows = plan.meter.windows
  return <div className={'plan-fold' + (plan.expanded ? ' expanded' : '')} aria-hidden={!plan.expanded}>
    <div><div className="plan-limits">
      {!windows.length && <span>Limits unavailable</span>}
      {windows.map(w => {
        const reset = resetTime(w, Date.now())
        return <div key={w.minutes} className={period(w)}>
          <div><i />{windowName(w.minutes)}<b className={tone(w)}>{percent(w)} left</b></div>
          <div className="plan-bar"><div style={{ width: percent(w) }} /></div>
          {reset ? <>{plan.expanded && <ResetCountdown window={w} />}Resets {reset.time}</> : 'Reset unknown'}
        </div>
      })}
    </div></div>
  </div>
}
