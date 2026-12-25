/**
 * What this browser runs on, and the phone layout. One column on a phone: `data-phone` on <html> switches the styles
 * (styles.css, "Phones"), `usePhone` the screens. The on-screen keyboard: iOS draws it over the page without making
 * the page smaller, so while it is open <html> has `data-keyboard` and `--vvh` / `--vvt` say which part is seen.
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
  const fit = () => {
    if (Math.abs(view.scale - 1) > 0.02) return // pinched in: the page stays as it is
    if (root.clientWidth !== width) { width = root.clientWidth; full = 0 }
    full = Math.max(full, root.clientHeight, view.height)
    const open = touch.matches && editable(document.activeElement) && full - view.height > 120
    root.toggleAttribute('data-keyboard', open)
    root.style.setProperty('--vvh', `${Math.round(view.height)}px`)
    root.style.setProperty('--vvt', `${Math.round(view.offsetTop)}px`)
    // iOS leaves the page pushed up after the keyboard goes.
    if (!open && window.scrollY) window.scrollTo(0, 0)
  }
  view.addEventListener('resize', fit)
  view.addEventListener('scroll', fit)
  document.addEventListener('focusin', fit)
  document.addEventListener('focusout', () => setTimeout(fit, 60))
  fit()
}
