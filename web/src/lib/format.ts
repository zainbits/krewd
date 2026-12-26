/** Short human times and text previews, as the phone shows them. */

export function shortAge(iso?: string | null, now = Date.now()): string {
  if (!iso) return ''
  const t = Date.parse(iso)
  if (Number.isNaN(t)) return ''
  const m = Math.floor((now - t) / 60_000)
  if (m < 1) return 'now'
  if (m < 60) return `${m}m`
  if (m < 24 * 60) return `${Math.floor(m / 60)}h`
  return new Date(t).toLocaleDateString(undefined, { day: 'numeric', month: 'short' })
}

/** "8:30" */
export const shortTime = (iso?: string | null) =>
  iso ? new Date(iso).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit', hour12: false }) : ''

/** "today", "tomorrow" or "Mon 17 Nov" */
export function dayOf(iso?: string | null): string {
  if (!iso) return ''
  const d = new Date(iso)
  const today = new Date()
  const tomorrow = new Date(today.getFullYear(), today.getMonth(), today.getDate() + 1)
  if (d.toDateString() === today.toDateString()) return 'today'
  if (d.toDateString() === tomorrow.toDateString()) return 'tomorrow'
  return d.toLocaleDateString(undefined, { weekday: 'short', day: 'numeric', month: 'short' })
}

export const isToday = (iso?: string | null) => !!iso && new Date(iso).toDateString() === new Date().toDateString()

export function elapsed(since: number, now = Date.now()): string {
  const s = Math.max(0, Math.floor((now - since) / 1000))
  const pad = (n: number) => String(n).padStart(2, '0')
  return s >= 3600 ? `${Math.floor(s / 3600)}:${pad(Math.floor(s / 60) % 60)}:${pad(s % 60)}` : `${Math.floor(s / 60)}:${pad(s % 60)}`
}

/** "in 2h", "in 5 min", "12 min late" for a due time. */
export function dueText(iso?: string | null, now = Date.now()): string {
  if (!iso) return ''
  const m = Math.round((Date.parse(iso) - now) / 60_000)
  const span = (n: number) => (Math.abs(n) >= 120 ? `${Math.round(Math.abs(n) / 60)}h` : `${Math.abs(n)} min`)
  if (m < 0) return `${span(m)} late`
  if (m === 0) return 'due now'
  return `in ${span(m)}`
}

/** A one-line preview of Markdown: link text without its address, no emphasis or code marks. */
export const plainPreview = (text: string) =>
  text
    .replace(/\[([^\]]+)]\([^)]*\)/g, '$1')
    .replace(/(\*\*|__|`)/g, '')
    .replace(/^\s*(#+|[-*]|\d+\.)\s+/gm, '')
    .replace(/\s+/g, ' ')
    .trim()

export function bytes(n?: number): string {
  if (n === undefined || n === null) return ''
  if (n < 1024) return `${n} B`
  if (n < 1024 ** 2) return `${(n / 1024).toFixed(n < 10 * 1024 ? 1 : 0)} KB`
  if (n < 1024 ** 3) return `${(n / 1024 ** 2).toFixed(1)} MB`
  return `${(n / 1024 ** 3).toFixed(1)} GB`
}

export const capitalize = (s: string) => (s ? s[0].toUpperCase() + s.slice(1) : s)

/** "just now", "4 min ago", "3 h ago", "2 days ago". */
export function ago(iso?: string | null, now = Date.now()): string {
  const m = Math.floor((now - Date.parse(iso ?? '')) / 60_000)
  if (Number.isNaN(m)) return 'earlier'
  if (m < 1) return 'just now'
  if (m < 60) return `${m} min ago`
  if (m < 60 * 24) return `${Math.floor(m / 60)} h ago`
  const days = Math.floor(m / (60 * 24))
  return days === 1 ? '1 day ago' : `${days} days ago`
}

/** "Started today at 10:42", null when the server does not say. */
export function chatStarted(iso?: string | null, now = new Date()): string | null {
  const at = new Date(iso ?? '')
  if (Number.isNaN(at.getTime())) return null
  const yesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1)
  const day = at.toDateString() === now.toDateString() ? 'today' : at.toDateString() === yesterday.toDateString() ? 'yesterday'
    : at.toLocaleDateString(undefined, { day: 'numeric', month: 'short', ...(at.getFullYear() === now.getFullYear() ? {} : { year: 'numeric' }) })
  return `Started ${day} at ${at.getHours()}:${String(at.getMinutes()).padStart(2, '0')}`
}

const MINI_WORDS = 9
/** The minimised message: "Your message · 126 words · 2 files", and how the text ends. [text] without its files and chats. */
export function miniWords(text: string, extras: string[]): [about: string, end: string] {
  const words = text.split(/\s+/).filter(Boolean)
  const count = words.length === 0 ? [] : [words.length === 1 ? '1 word' : `${words.length} words`]
  const end = words.slice(-MINI_WORDS).join(' ')
  return [['Your message', ...count, ...extras].join(' · '), words.length > MINI_WORDS ? `… ${end}` : end]
}

/** Tokens in short: 400000 is "400k", 1000000 is "1M". */
export const tokensShort = (n: number) => (n >= 1e6 ? `${+(n / 1e6).toFixed(2)}M` : `${Math.round(n / 1000)}k`)

/** The context card's line: what is used, the window, and what is left of it. */
export const contextLine = (used: number, size: number) => `${used.toLocaleString('en')} of ${size.toLocaleString('en')} tokens · ${Math.max(0, size - used).toLocaleString('en')} left`
