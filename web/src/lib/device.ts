/**
 * What this browser runs on, and the phone layout. One column on a phone: `data-phone` on <html> switches the styles
 * (styles.css, "Phones"), `usePhone` the screens. The on-screen keyboard: iOS draws it over the page without making
 * the page smaller, so while it is open <html> has `data-keyboard` and `--vvh` / `--vvt` say which part is seen.
 * `--kb` is the height the keyboard last had here and `--kb-now` what it takes now: the bottom panel (ui/BottomPanel)
 * takes the rest of `--kb`, so going from one to the other moves nothing.
 */
import { useSyncExternalStore } from 'react'

const ua = navigator.userAgent
/** An iPhone or iPad, in any browser: they all run on Safari's engine there (an iPad calls itself a Mac). */
export const IOS = /iPhone|iPad|iPod/.test(ua) || (/Mac/.test(navigator.platform) && navigator.maxTouchPoints > 1)
export const ANDROID = /Android/.test(ua)
/** Safari's engine: passkey prompts and the share sheet open only right after a tap (lib/tap.ts). */
export const WEBKIT = IOS || (/Safari\//.test(ua) && !/Chrome|Chromium|Edg|Android/.test(ua))

/** Opened from the home screen, as an app of its own (with its own storage on an iPhone). */
export const installed = () => matchMedia('(display-mode: standalone)').matches || (navigator as { standalone?: boolean }).standalone === true

const phone = matchMedia('(max-width: 760px), (max-height: 500px) and (pointer: coarse)')
const touch = matchMedia('(hover: none) and (pointer: coarse)')
/** Fingers and an on-screen keyboard: Enter is a new line, nothing takes the keyboard by itself. */
export const isTouch = () => touch.matches

export const usePhone = () =>
  useSyncExternalStore((f) => { phone.addEventListener('change', f); return () => phone.removeEventListener('change', f) }, () => phone.matches)
export const isPhone = () => phone.matches

export const deviceName = /iPhone|iPod/.test(ua) ? 'iPhone' : IOS ? 'iPad' : ANDROID ? 'Android' : /Mac OS X/.test(ua) ? 'Mac' : /Windows/.test(ua) ? 'Windows' : /Linux/.test(ua) ? 'Linux' : ''

/** What confirms a sensitive step here, as its owner knows it. iPhones with a home button have Touch ID. */
export const presenceName = deviceName === 'iPhone' ? (Math.max(screen.width, screen.height) <= 736 ? 'Touch ID' : 'Face ID')
  : deviceName === 'iPad' ? 'Face ID or Touch ID' : ANDROID ? 'your fingerprint or screen lock' : deviceName === 'Windows' ? 'Windows Hello' : 'Touch ID'

const editable = (el: Element | null) => el instanceof HTMLElement && (el.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(el.tagName))

/** The on-screen keyboard: whether it is open, and how much of the page it takes. */
let keyboard = { open: false, covers: 0 }
const keyboardWatchers = new Set<() => void>()
const watchKeyboard = (f: () => void) => { keyboardWatchers.add(f); return () => { keyboardWatchers.delete(f) } }
export const keyboardNow = () => keyboard
export const useKeyboard = () => useSyncExternalStore(watchKeyboard, () => keyboard)

/** Lower than this is a toolbar or a real keyboard's bar, not a keyboard's height to copy. */
const LEAST_KEYBOARD = 140
const KEYBOARD_KEY = 'krewd.keyboard'
/** The keyboard's height as last seen, by the page's width (a phone on its side has a lower one). */
function readKeyboards(): Record<string, number> {
  try { return JSON.parse(localStorage.getItem(KEYBOARD_KEY) ?? '{}') ?? {} } catch { return {} }
}

export function watchViewport() {
  const root = document.documentElement
  const mark = () => root.toggleAttribute('data-phone', phone.matches)
  phone.addEventListener('change', mark)
  mark()
  const view = window.visualViewport
  if (!view) return
  // The page's height with no keyboard, at this width. (Android makes the page itself smaller, iOS does not.)
  let full = 0
  let width = 0
  let settled: ReturnType<typeof setTimeout> | undefined
  /** The panel's height: the keyboard's; not seen yet at this width, about what one takes. */
  const size = () => {
    const seen = readKeyboards()[width] ?? (width > full ? full * 0.5 : Math.min(full * 0.4, 340))
    root.style.setProperty('--kb', `${Math.round(Math.min(Math.max(seen, Math.min(LEAST_KEYBOARD, full * 0.4)), full * 0.62))}px`)
  }
  const remember = () => {
    if (keyboard.open && keyboard.covers >= LEAST_KEYBOARD && root.clientWidth === width) {
      localStorage.setItem(KEYBOARD_KEY, JSON.stringify({ ...readKeyboards(), [width]: keyboard.covers }))
      size()
    }
  }
  const fit = () => {
    if (Math.abs(view.scale - 1) > 0.02) return // pinched in: the page stays as it is
    const before = `${width} ${full}`
    if (root.clientWidth !== width) { width = root.clientWidth; full = 0 }
    full = Math.max(full, root.clientHeight, view.height)
    if (`${width} ${full}` !== before) size()
    const open = touch.matches && editable(document.activeElement) && full - view.height > 120
    root.toggleAttribute('data-keyboard', open)
    root.style.setProperty('--vvh', `${Math.round(view.height)}px`)
    root.style.setProperty('--vvt', `${Math.round(view.offsetTop)}px`)
    // What the app's own box has lost (styles.css, Phones): on iOS only while it is cut to the part seen.
    const lost = Math.round(full - (open ? view.height : root.clientHeight))
    const covers = touch.matches && lost > 120 ? lost : 0
    root.style.setProperty('--kb-now', `${covers}px`)
    // iOS leaves the page pushed up after the keyboard goes.
    if (!open && window.scrollY) window.scrollTo(0, 0)
    if (open !== keyboard.open || covers !== keyboard.covers) {
      keyboard = { open, covers }
      keyboardWatchers.forEach((f) => f())
      clearTimeout(settled)
      settled = setTimeout(remember, 350) // not a height it only passes on its way
    }
  }
  view.addEventListener('resize', fit)
  view.addEventListener('scroll', fit)
  document.addEventListener('focusin', fit)
  document.addEventListener('focusout', () => setTimeout(fit, 60))
  fit()
}
