/**
 * How strongly glass surfaces (composer, top bar, queue, menus, cards) blur what is behind them: 0 (no blur) to
 * MAX_BLUR pixels. This browser's own choice (localStorage), as light or dark; it sets --glass-filter (kit.css).
 */
export const DEFAULT_BLUR = 28
export const MAX_BLUR = 48
const KEY = 'krewd.glass_blur'

export function readBlur(): number {
  const n = Number(localStorage.getItem(KEY))
  return localStorage.getItem(KEY) !== null && Number.isFinite(n) ? Math.min(MAX_BLUR, Math.max(0, Math.round(n))) : DEFAULT_BLUR
}

export function applyBlur(px: number) {
  // Safari before 18 (only the prefixed name) cannot blur with a custom property: a nearly solid glass keeps text readable.
  if (!CSS.supports('backdrop-filter', 'blur(1px)')) document.documentElement.style.setProperty('--glass', 'color-mix(in srgb, var(--surface-container-high) 96%, transparent)')
  document.documentElement.style.setProperty('--glass-filter', px > 0 ? `blur(${px}px) saturate(1.8)` : 'none')
}

export function saveBlur(px: number) {
  localStorage.setItem(KEY, String(px))
  applyBlur(px)
}
