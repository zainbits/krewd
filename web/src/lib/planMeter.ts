/** The server sends the centre/top window first (5 hours, else shortest), then the weekly one. */
export type PlanWindow = { minutes: number; used_percent: number; resets_at: string | null }
export type Meter = { state: 'ok' | 'hidden' | 'unavailable'; windows: PlanWindow[] }

export function windowName(n: number) {
  if (n === 10080) return 'Weekly'
  if (n % 1440 === 0) return `${n / 1440}-day`
  return n % 60 === 0 ? `${n / 60}-hour` : `${n}-minute`
}

export function resetTime(window: PlanWindow, now: number) {
  const at = Date.parse(window.resets_at ?? '')
  if (!Number.isFinite(at)) return null
  const when = new Date(at)
  const day: Intl.DateTimeFormatOptions = when.toDateString() === new Date(now).toDateString() ? {}
    : at - now >= 6 * 86400000 ? { month: 'short', day: 'numeric' } : { weekday: 'short' }
  const time = when.toLocaleString(undefined, { ...day, hour: 'numeric', minute: '2-digit' })
  const m = Math.ceil((at - now) / 60000)
  const left = m <= 0 ? 'Reset due' : m >= 1440 ? `in ${Math.floor(m / 1440)}d ${Math.floor(m / 60) % 24}h ${m % 60}m`
    : m >= 60 ? `in ${Math.floor(m / 60)}h ${m % 60}m` : `in ${m}m`
  return { time, left }
}

export function lowWindow(windows: PlanWindow[], now: number) {
  return windows.filter(w => w.used_percent >= 85 && (!w.resets_at || Date.parse(w.resets_at) > now))
    .sort((a, b) => b.used_percent - a.used_percent)[0]
}
